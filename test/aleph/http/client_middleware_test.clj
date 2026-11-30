(ns aleph.http.client-middleware-test
  (:require
   [aleph.http.client-middleware :as middleware]
   [aleph.http.schema :as schema]
   [aleph.testutils]
   [clojure.java.io :as io]
   [clojure.test :as t :refer [deftest is testing]]
   [malli.core :as m]
   [malli.generator :as mg]
   [manifold.deferred :as d]
   [manifold.stream :as s])
  (:import
   (clojure.lang ExceptionInfo)
   (java.net URLDecoder)))

(deftest test-empty-query-string
  (is (= "" (middleware/generate-query-string {})))
  (is (= "" (middleware/generate-query-string {} "text/plain; charset=utf-8")))
  (is (= "" (middleware/generate-query-string {} "text/html;charset=ISO-8859-1"))))

(deftest test-basic-auth-value-encoding
  ;; see https://tools.ietf.org/html/rfc2617#page-5
  (is (= "Basic Og==" (middleware/basic-auth-value nil)))
  (is (= "Basic Og==" (middleware/basic-auth-value [])))
  (is (= "Basic " (middleware/basic-auth-value "")))
  (is (= "Basic dXNlcm5hbWU6cGFzc3dvcmQ=" (middleware/basic-auth-value "username:password")))
  (is (= "Basic dXNlcm5hbWU6cGFzc3dvcmQ=" (middleware/basic-auth-value ["username" "password"])))
  (is (= "Basic dXNlcm5hbWU6" (middleware/basic-auth-value ["username"])))
  (is (= "Basic dXNlcm5hbWU=" (middleware/basic-auth-value "username"))))

(deftest test-coerce-form-params
  (is (= "{\"foo\":\"bar\"}" (middleware/coerce-form-params {:content-type :json
                                                             :form-params {:foo :bar}})))
  (is (= "[\"^ \",\"~:foo\",\"~:bar\"]"
        (slurp (middleware/coerce-form-params {:content-type :transit+json
                                               :form-params {:foo :bar}}))))
  (is (= "{:foo :bar}" (middleware/coerce-form-params {:content-type :edn
                                                       :form-params {:foo :bar}})))
  (is (= "foo=%3Abar" (middleware/coerce-form-params {:content-type :default
                                                      :form-params {:foo :bar}})))
  (is (= "foo=%3Abar&foo=%3Abaz"
        (middleware/coerce-form-params {:content-type :default
                                        :form-params {:foo [:bar :baz]}})))
  (is (= "foo[]=%3Abar&foo[]=%3Abaz"
        (middleware/coerce-form-params {:content-type :default
                                        :multi-param-style :array
                                        :form-params {:foo [:bar :baz]}})))
  (is (= "foo[0]=%3Abar&foo[1]=%3Abaz"
        (middleware/coerce-form-params {:content-type :default
                                        :multi-param-style :indexed
                                        :form-params {:foo [:bar :baz]}})))
  (is (= (middleware/coerce-form-params {:content-type :default
                                         :form-params {:foo :bar}})
        (middleware/coerce-form-params {:form-params {:foo :bar}}))))

(deftest test-coerce-response-body
  (is (= "foo" (:body (middleware/coerce-response-body
                       {:as :string}
                       {:body (s/->source ["f" "o" "o"])}))))
  (is (= {:foo "bar"} (:body (middleware/coerce-response-body
                              {:as :clojure}
                              {:body "{:foo \"bar\"}"})))))

(deftest test-nested-query-params
  (let [req {:request-method :get
             :query-params {:foo {:bar "baz"}}}
        {:keys [query-string]} (reduce #(%2 %1) req middleware/default-middleware)]
    (is (= "foo[bar]=baz" (URLDecoder/decode ^String query-string "UTF-8")))))

(deftest test-cookie-store
  (let [c1 {:name "id"
            :value "42"
            :domain "domain.com"
            :path "/"
            :max-age nil
            :http-only? true
            :secure? false}
        c2 {:name "track"
            :value "off"
            :domain "domain.com"
            :path "/"
            :max-age nil
            :http-only? true
            :secure? true}
        c3 {:name "track"
            :value "on"
            :domain "domain.com"
            :path "/blog"
            :max-age nil
            :http-only? true
            :secure? true}
        c4 {:name "subdomain"
            :value "detect"
            :domain "subdomain.com"}
        c5 (middleware/decode-set-cookie-header "outdated=val; Domain=outdomain.com; Expires=Wed, 21 Oct 2015 07:28:00 GMT")
        cs (middleware/in-memory-cookie-store [c1 c2 c3 c4 c5])
        spec middleware/default-cookie-spec
        dc (middleware/decode-set-cookie-header "id=42; Domain=domain.com; Path=/; HttpOnly")]
    (is (= c1 dc))
    (is (= "id=42; track=off" (-> (middleware/add-cookie-header cs spec {:url "https://domain.com/"})
                                (get-in  [:headers "cookie"])))
      "emit cookie for /blog path")
    (is (= "id=42" (-> (middleware/add-cookie-header cs spec {:url "http://domain.com/"})
                     (get-in  [:headers "cookie"])))
      "http request should not set secure cookies")
    (is (= "id=42; track=on" (-> (middleware/add-cookie-header cs spec {:url "https://domain.com/blog"})
                               (get-in  [:headers "cookie"])))
      "the most specific path")
    (is (= "subdomain=detect" (-> (middleware/add-cookie-header cs spec {:url "https://www.subdomain.com"})
                                (get-in [:headers "cookie"])))
      "subdomain should match w/o leading dot under latest specifications")
    (is (nil? (-> (middleware/add-cookie-header cs spec {:url "https://anotherdomain.com/"})
                (get-in  [:headers "cookie"])))
      "domain mistmatch")
    (is (nil? (-> (middleware/add-cookie-header cs spec {:url "https://outdomain.com/"})
                (get-in [:headers "cookie"])))
      "should not set expired")
    (is (= "no_override"
          (-> (middleware/wrap-cookies {:cookie-store cs
                                        :cookie-spec spec
                                        :url "https://domain.com/"
                                        :headers {"cookie" "no_override"}})
            (get-in  [:headers "cookie"])))
      "no attempts to override when header is already set")
    (is (= "id=44" (-> (middleware/wrap-cookies {:url "https://domain.com/"
                                                 :cookies [{:name "id"
                                                            :value "44"
                                                            :domain "domain.com"}]})
                     (get-in [:headers "cookie"])))
      "accept cookies from req directly")
    (is (= "name=John" (-> (middleware/wrap-cookies {:url "https://domain.com/"
                                                     :cookies [{:name "name" :value "John"}]
                                                     :cookie-store cs})
                         (get-in [:headers "cookie"])))
      "explicitly set cookies override cookie-store even when specified")
    (is (nil? (middleware/decode-set-cookie-header ""))
        "empty set-cookie header doesn't crash")))

(defn req->query-string [req]
  (let [^String query-string (:query-string (reduce #(%2 %1) req middleware/default-middleware))]
    (URLDecoder/decode query-string "UTF-8")))

(defn req->body-raw [req]
  (:body (reduce #(%2 %1) req middleware/default-middleware)))

(defn req->body-decoded [req]
  (URLDecoder/decode ^String (req->body-raw req) "UTF-8"))

(deftest test-nested-params
  (is (= "foo[bar]=baz" (req->query-string {:request-method :get
                                            :query-params {:foo {:bar "baz"}}})))
  (is (= "foo[bar]=baz" (req->query-string {:request-method :get
                                            :query-params {:foo {:bar "baz"}}
                                            :content-type :json})))
  (is (= "foo[bar]=baz" (req->query-string {:request-method :get
                                            :query-params {:foo {:bar "baz"}}
                                            :ignore-nested-query-string false})))
  (is (= "foo={:bar \"baz\"}" (req->query-string {:request-method :get
                                                  :query-params {:foo {:bar "baz"}}
                                                  :ignore-nested-query-string true})))
  (is (= "foo[bar]=baz" (req->body-decoded {:method :post
                                            :form-params {:foo {:bar "baz"}}})))
  (is (= "foo[bar]=baz" (req->body-decoded {:method :post
                                            :flatten-nested-form-params true
                                            :form-params {:foo {:bar "baz"}}})))
  (is (= "foo={:bar \"baz\"}" (req->body-decoded {:method :post
                                                  :flatten-nested-form-params false
                                                  :form-params {:foo {:bar "baz"}}})))
  (is (= "foo={:bar \"baz\"}" (req->body-decoded {:method :post
                                                  :flatten-nested-keys []
                                                  :form-params {:foo {:bar "baz"}}})))
  (is (= "foo={:bar \"baz\"}" (req->body-decoded {:method :post
                                                  :flatten-nested-keys [:query-params]
                                                  :form-params {:foo {:bar "baz"}}})))
  (is (= "foo[bar]=baz" (req->body-decoded {:method :post
                                            :flatten-nested-keys [:form-params]
                                            :form-params {:foo {:bar "baz"}}})))
  (is (= "{\"foo\":{\"bar\":\"baz\"}}"
        (req->body-raw {:method :post
                        :content-type :json
                        :form-params {:foo {:bar "baz"}}}))))

(deftest test-query-string-multi-param
  (is (= "name=John" (middleware/generate-query-string {:name "John"})))
  (is (= "name=John&name=Mark" (middleware/generate-query-string {:name ["John" "Mark"]})))
  (is (= "name=John&name=Mark"
        (middleware/generate-query-string {:name ["John" "Mark"]} nil :default)))
  (is (= "name[]=John&name[]=Mark"
        (middleware/generate-query-string {:name ["John" "Mark"]} nil :array)))
  (is (= "name[0]=John&name[1]=Mark"
        (middleware/generate-query-string {:name ["John" "Mark"]} nil :indexed))))


(deftest test-wrap-validation
  (doseq [req (mg/sample schema/ring-request)]
    (is (middleware/wrap-validation req)))

  (testing "Request methods can be strings"
    (is (middleware/wrap-validation {:remote-addr    "localhost"
                                     :server-name    "computer"
                                     :scheme         :http
                                     :request-method "GET"})))

  (is (thrown-with-msg?
        IllegalArgumentException
        #"Invalid spec.*:in \[:request-method\].*:type :malli.core/missing-key"
        (middleware/wrap-validation {})))
  (is (thrown-with-msg?
        IllegalArgumentException
        #"Invalid spec.*:in \[:content-length\].*:value \"10\""
        (middleware/wrap-validation {:request-method :post
                                     :content-length "10"})))
  (is (thrown-with-msg?
        IllegalArgumentException
        #"Invalid spec.*:in \[:content-type\].*:value 10"
        (middleware/wrap-validation {:request-method :post
                                     :content-type 10}))))

(deftest test-handle-error-status
  (let [handle-error-status (fn [req rsp]
                              (deref (d/chain (middleware/handle-error-status req rsp))
                                     1000
                                     ::timeout))]
    (testing "response body is input stream"
      (try
        (let [rsp (handle-error-status {:throw-exceptions? true}
                                       {:status 400
                                        :body (io/input-stream (.getBytes "hello"))})]
          (is (= ::thrown? rsp) "should have thrown"))
        (catch Exception e
          (is (instance? ExceptionInfo e))
          (is (= 400 (:status (ex-data e))))
          (is (= "hello" (some-> e ex-data :body slurp))))))
    (testing "response body is manifold stream"
      (try
        (let [rsp (handle-error-status {:throw-exceptions? true}
                                       {:status 400
                                        :body (doto (s/stream 1)
                                                (s/put! "hello")
                                                (s/close!))})]
          (is (= ::thrown? rsp) "should have thrown"))
        (catch Exception e
          (is (instance? ExceptionInfo e))
          (is (= 400 (:status (ex-data e))))
          (is (= "hello" (some-> e ex-data :body s/take! (deref 100 :timeout)))))))
    (testing "response body is nil"
      (try
        (let [rsp (handle-error-status {:throw-exceptions? true}
                                       {:status 400
                                        :body nil})]
          (is (= ::thrown? rsp) "should have thrown"))
        (catch Exception e
          (is (instance? ExceptionInfo e))
          (is (= 400 (:status (ex-data e))))
          (is (nil? (-> e ex-data :body))))))
    (testing "response body is string (e.g. via `:as :string`)"
      (try
        (let [rsp (handle-error-status {:throw-exceptions? true}
                                       {:status 400
                                        :body "hello"})]
          (is (= ::thrown? rsp) "should have thrown"))
        (catch Exception e
          (is (instance? ExceptionInfo e))
          (is (= 400 (:status (ex-data e))))
          (is (= "hello" (-> e ex-data :body))))))
    (testing "error status but :throw-exceptions is false"
      (let [rsp (handle-error-status {:throw-exceptions? false}
                                     {:status 400})]
        (is (= 400 (:status rsp)))))))

(aleph.testutils/instrument-tests-with-dropped-error-deferred-detection!)

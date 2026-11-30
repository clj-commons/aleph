(ns aleph.http.compression-test
  (:require [aleph.http :as http]
            [aleph.http.compression :refer :all]
            [aleph.netty :as netty]
            [aleph.resource-leak-detector]
            [aleph.testutils :refer [str=]]
            [clojure.test :refer :all]
            [manifold.stream :as s]))


(deftest target-encodings-test
  (let [accept->content {""             nil
                         ","            nil
                         "identity"     nil
                         "unknown"      nil
                         "*"            "br"
                         "br"           "br"
                         "br ; q=0.1"   "br"
                         "unknown, br"  "br"
                         "br, gzip"     "br"
                         "gzip, br"     "br"
                         "identity, br" "br"
                         "gzip"         "gzip"
                         "gzip ; q=0.1" "gzip"}]
    (doseq [[accept content] accept->content]
      (is (str= content (->> accept
                             parse-accept-encoding
                             (choose-codec available-compressor-options)))
          (str "Accept-Encoding \""
               accept
               "\" should have chosen "
               (if (some? content)
                 (str "\"" content "\"")
                 "nil"))))))


(deftest accept-encoding-qvalues-pick-highest-q
  ;; Netty 4.2.21 made `HttpContentCompressor` honour Accept-Encoding
  ;; q-values: the encoding with the highest q-value must win, not the
  ;; server's preference order.
  (let [port 8087
        ^io.aleph.dirigiste.IPool pool (http/connection-pool {})
        server (http/start-server
                 (fn [_] {:status 200
                          :headers {"content-type" "text/plain"}
                          :body (s/->source (repeat 1024 "qwerty"))})
                 {:port port
                  :shutdown-timeout 0
                  :compression? true})]
    (try
      (doseq [[accept expected] {"gzip;q=1, br;q=0.5" "gzip"
                                  "br;q=0.5, gzip;q=1.0" "gzip"
                                  "gzip;q=0.1, br;q=0.8" "br"}]
        (let [rsp @(http/get (str "http://localhost:" port "/")
                             {:headers {"accept-encoding" accept}
                              :pool pool})]
          (is (= 200 (:status rsp))
              (str "Accept-Encoding " accept " returned non-200"))
          (is (= expected (get-in rsp [:headers "content-encoding"]))
              (str "Accept-Encoding " accept " should pick " expected))))
      (finally
        (.close ^java.io.Closeable server)
        (netty/wait-for-close server)
        (.shutdown pool)))))

(aleph.resource-leak-detector/instrument-tests!)

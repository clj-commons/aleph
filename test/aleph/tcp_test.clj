(ns aleph.tcp-test
  (:require
   [aleph.netty :as netty]
   [aleph.resource-leak-detector]
   [aleph.tcp :as tcp]
   [aleph.testutils :refer [bound-channel]]
   [clj-commons.byte-streams :as bs]
   [clojure.test :refer [deftest testing is]]
   [manifold.stream :as s]))

(defn echo-handler [s _]
  (s/connect s s))

(defmacro with-server [server & body]
  `(let [server# ~server]
     (try
       ~@body
       (finally
         (.close ^java.io.Closeable server#)))))

(deftest test-echo
  (let [server (tcp/start-server echo-handler {:port 0 :shutdown-timeout 0})]
    (with-server server
      (let [c @(tcp/client {:host "localhost", :port (netty/port server)})]
        (s/put! c "foo")
        (is (= "foo" (bs/to-string @(s/take! c))))))))

(deftest test-transport
  (testing "epoll"
    (try
      (let [server (tcp/start-server echo-handler {:port 0 :shutdown-timeout 0 :transport :epoll})]
        (with-server server
          (let [c @(tcp/client {:host "localhost", :port (netty/port server) :transport :epoll})]
            (s/put! c "foo")
            (is (= "foo" (bs/to-string @(s/take! c)))))))
      (catch Exception _
        (is (not (netty/epoll-available?))))))

  (testing "kqueue"
    (try
      (let [server (tcp/start-server echo-handler {:port 0 :shutdown-timeout 0 :transport :kqueue})]
        (with-server server
          (let [c @(tcp/client {:host "localhost", :port (netty/port server) :transport :kqueue})]
            (s/put! c "foo")
            (is (= "foo" (bs/to-string @(s/take! c)))))))
      (catch Exception _
        (is (not (netty/kqueue-available?))))))

  (testing "io-uring"
    (try
      (let [server (tcp/start-server echo-handler {:port 0 :shutdown-timeout 0 :transport :io-uring})]
        (with-server server
          (let [c @(tcp/client {:host "localhost", :port (netty/port server) :transport :io-uring})]
            (s/put! c "foo")
            (is (= "foo" (bs/to-string @(s/take! c)))))))
      (catch Exception _
        (is (not (netty/io-uring-available?)))))))

(deftest test-listen-socket
  (testing "the :port option is not required when :listen-socket is passed"
    (let [port 8083]
      (with-open [channel (bound-channel port)]
        (with-server (tcp/start-server echo-handler {:listen-socket channel :shutdown-timeout 0})
          (let [c @(tcp/client {:host "localhost" :port port})]
            (s/put! c "foo")
            (is (= "foo" (bs/to-string @(s/take! c)))))))))

  (testing "the listen-socket option is unsupported with the io-uring transport"
    ;; When io_uring is unavailable (e.g. inside an unprivileged container,
    ;; or on Java 8), `ensure-transport-available!` fires instead, which is
    ;; the correct failure mode, too. Only assert the specific listen-socket
    ;; error when io_uring is actually available.
    (if (netty/io-uring-available?)
      (with-open [channel (bound-channel 8084)]
        (is (thrown-with-msg?
              IllegalArgumentException
              #"The listen-socket option is not supported with this transport"
              (tcp/start-server echo-handler {:listen-socket channel
                                               :shutdown-timeout 0
                                               :transport :io-uring}))))
      (is (thrown?
            IllegalArgumentException
            (tcp/start-server echo-handler {:port 0
                                             :listen-socket nil
                                             :shutdown-timeout 0
                                             :transport :io-uring}))))))

(aleph.resource-leak-detector/instrument-tests!)
(aleph.testutils/instrument-tests-with-dropped-error-deferred-detection!)

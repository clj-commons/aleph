(ns aleph.testutils
  (:require [clojure.string :as str]
            [manifold.deferred :as d]
            manifold.test)
  (:import (io.netty.util AsciiString)
           (java.net InetSocketAddress)
           (java.nio.channels ServerSocketChannel)))

(defn str=
  "AsciiString-aware equals"
  [^CharSequence x ^CharSequence y]
  (AsciiString/contentEquals x y))

(defn bound-channel
  "Returns a new server-socket channel bound to a `port`."
  ^ServerSocketChannel [port]
  (doto (ServerSocketChannel/open)
    (.bind (InetSocketAddress. port))))

(def ^:const conn-closed-retry-attempts
  "How many times to retry a request that failed because its connection was
  closed underneath it. The HTTP/2 connection preface race tracked in
  clj-commons/aleph#772 / netty/netty#16142 kills a freshly-established
  connection every so often; the server is never at fault and a retry on a new
  connection always succeeds, so the tests retry instead of failing."
  3)

(defn retry-conn-closed
  "Runs (thunk), retrying when it fails with the connection-closed
  ExceptionInfo that aleph.http/rsp-handler produces when the underlying
  connection was closed before a response arrived (see #772 / netty#16142).
  Each attempt is dereferenced on the calling thread, so dynamic bindings
  (e.g. the test pool) are preserved across retries. Always returns a
  deferred: the last attempt's result, or its error as an error-deferred,
  so `deref`/`d/timeout!`/`d/zip`-based tests keep their semantics."
  [thunk]
  (let [result (loop [attempt 1]
                 (let [attempt-result (try
                                        (let [d (thunk)]
                                          (if (manifold.deferred/deferred? d)
                                            (deref (manifold.deferred/timeout! d 60000))
                                            d))
                                        (catch Exception e e))]
                   (cond
                     ;; The #772 / netty#16142 symptom: retry on a new connection.
                     (and (instance? clojure.lang.ExceptionInfo attempt-result)
                          (str/includes? (or (ex-message attempt-result) "") "connection was closed")
                          (< (long attempt) conn-closed-retry-attempts))
                     (recur (inc attempt))

                     :else attempt-result)))]
    ;; Always return a deferred, so callers can keep using deref /
    ;; d/timeout! / d/zip on the result; errors propagate via error-deferred.
    (if (instance? Throwable result)
      (d/error-deferred result)
      (d/success-deferred result))))

(defn instrument-tests-with-dropped-error-deferred-detection! []
  (when (= "true" (System/getProperty "aleph.testutils.detect-dropped-error-deferreds"))
    (manifold.test/instrument-tests-with-dropped-error-detection!)))

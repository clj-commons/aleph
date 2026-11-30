(ns aleph.testutils
  (:require [clojure.string :as str]
            [manifold.deferred :as d]
            manifold.test)
  (:import (io.netty.util AsciiString)
           (java.net InetSocketAddress)
           (java.nio.channels ClosedChannelException ServerSocketChannel)))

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

(defn- conn-closed-race?
  "True for the observed faces of the #772 / netty#16142 preface race,
  all of which mean 'the connection died underneath the request': the
  late symptom (rsp-handler's 'connection was closed' ExceptionInfo,
  raised when the connection dies with the response pending), the early
  one (a ClosedChannelException while opening an HTTP/2 stream on a
  connection the race has just killed), and the pooled one (the
  'Channel is inactive/closed.' ExceptionInfo aleph.http.client throws
  when it picks a connection that died during establishment)."
  [e]
  (or (and (instance? clojure.lang.ExceptionInfo e)
           (let [msg (or (ex-message e) "")]
             (or (str/includes? msg "connection was closed")
                 (str/includes? msg "Channel is inactive/closed."))))
      (instance? ClosedChannelException e)))

(defn retry-conn-closed
  "Runs (thunk), retrying when it fails with a symptom of the
  connection-closed race tracked in clj-commons/aleph#772 /
  netty/netty#16142 (see `conn-closed-race?`). Non-blocking: the result
  is only inspected via deferred callbacks, so concurrent callers keep
  their concurrency; each retry runs the thunk again through bound-fn* so
  dynamic bindings (e.g. the test pool) survive the hop to the callback
  thread. Always returns a deferred: the last attempt's result, or its
  error as an error-deferred."
  [thunk]
  (let [thunk (bound-fn* thunk)]
    (letfn [(attempt [n]
              (d/catch' (thunk)
                        (fn [e]
                          ;; The #772 / netty#16142 symptom: retry on a new connection.
                          (if (and (conn-closed-race? e)
                                   (< (long n) conn-closed-retry-attempts))
                            (attempt (inc n))
                            (throw e)))))]
      (attempt 1))))

(defn instrument-tests-with-dropped-error-deferred-detection! []
  (when (= "true" (System/getProperty "aleph.testutils.detect-dropped-error-deferreds"))
    (manifold.test/instrument-tests-with-dropped-error-detection!)))

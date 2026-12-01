(ns aleph.netty.test
  "Test-only helpers for code that uses Aleph's Netty integration.

   Requires `io.netty/netty-pkitesting` on the classpath; Aleph itself does
   not depend on it, so library users have to add it themselves. It is part
   of the `:dev` profile of Aleph's build."
  (:require [aleph.netty :as netty])
  (:import (io.netty.pkitesting CertificateBuilder)))

(defn self-signed-ssl-context
  "A self-signed SSL context for servers.

   Never use in production. Even if you control all clients, and want to use
   a self-signed cert internally, do not use this fn, because it is only
   meant for testing and uses an insecure PRNG."
  ([]
   (self-signed-ssl-context "localhost"))
  ([hostname]
   (self-signed-ssl-context hostname {}))
  ([hostname opts]
   (let [bundle (-> (CertificateBuilder.)
                    (.subject (str "cn=" hostname))
                    (.setIsCertificateAuthority true)
                    (.addSanDnsName hostname)
                    (.buildSelfSigned))
         key-pair (.getKeyPair bundle)]
     (netty/ssl-server-context
       (assoc opts
              :private-key (.getPrivate key-pair)
              :certificate-chain [(.getCertificate bundle)])))))

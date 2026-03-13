(ns voice.adapter.ws-server
  "JVM-side WebSocket + HTTP server using http-kit.

   Serves the static PWA files, handles WebSocket connections for
   real-time transcript relay, and accepts audio uploads for
   whisper.cpp transcription.

   See: https://http-kit.github.io/server.html"
  (:require [malli.core :as m]
            [org.httpkit.server :as http]
            [clojure.java.io :as io]
            [clojure.edn :as edn]
            [clojure.string :as str])
  (:import [java.io File]))

;; --- State ---

(defonce ^:private server-state
  (atom {:server nil
         :clients #{}       ;; Set of WebSocket channels
         :pending-audio {}  ;; audio-id -> {:web-speech-text ... :channel ...}
         }))

;; --- WebSocket management ---

(defn broadcast!
  "Sends an EDN message to all connected WebSocket clients."
  [msg]
  (let [text (pr-str msg)]
    (doseq [ch (:clients @server-state)]
      (http/send! ch text false))))

(m/=> broadcast! [:=> [:cat :any] :any])

(defn- handle-text-message
  "Processes an incoming text (EDN) WebSocket message."
  [ch text on-audio-received]
  (let [msg (edn/read-string text)]
    (case (:type msg)
      ;; Audio metadata arrives before the binary audio data
      :audio-metadata
      (swap! server-state assoc-in [:pending-audio (:audio-id msg)]
             {:web-speech-text (:web-speech-text msg)
              :format (:format msg)
              :channel ch})

      ;; Client identifies itself as a dashboard (for targeted messages later)
      :dashboard-connect
      nil ;; All clients get broadcasts for now

      ;; Default: echo or ignore
      (println "Unknown message type:" (:type msg)))))

(defn- handle-binary-message
  "Processes incoming binary data (audio blob).
   Saves to a temp file and invokes the on-audio-received callback."
  [ch bytes on-audio-received]
  ;; Find the pending audio metadata for this channel
  (let [pending (:pending-audio @server-state)
        ;; Find the most recent pending audio for this channel
        [audio-id metadata] (first (filter (fn [[_ v]] (= (:channel v) ch)) pending))]
    (when (and audio-id metadata on-audio-received)
      ;; Save audio to temp file
      (let [temp-file (File/createTempFile "voice-" ".webm")]
        (io/copy (java.io.ByteArrayInputStream. bytes) temp-file)
        ;; Remove from pending
        (swap! server-state update :pending-audio dissoc audio-id)
        ;; Invoke the callback with all the info
        (on-audio-received
          {:audio-id audio-id
           :audio-file (.getAbsolutePath temp-file)
           :web-speech-text (:web-speech-text metadata)
           :format (:format metadata)})))))

;; --- HTTP handlers ---

(defn- serve-static
  "Serves static files from the public/ directory."
  [public-dir request]
  (let [path (let [uri (:uri request)]
               (if (= "/" uri) "/index.html" uri))
        file (io/file public-dir (subs path 1))]
    (if (.exists file)
      {:status 200
       :headers {"Content-Type" (cond
                                  (str/ends-with? path ".html") "text/html"
                                  (str/ends-with? path ".js") "application/javascript"
                                  (str/ends-with? path ".css") "text/css"
                                  (str/ends-with? path ".json") "application/json"
                                  (str/ends-with? path ".webmanifest") "application/manifest+json"
                                  (str/ends-with? path ".svg") "image/svg+xml"
                                  (str/ends-with? path ".png") "image/png"
                                  :else "application/octet-stream")}
       :body file}
      {:status 404 :body "Not found"})))

(defn- ws-handler
  "WebSocket upgrade handler. Manages client connections and message routing."
  [request on-audio-received]
  (http/as-channel request
    {:on-open    (fn [ch]
                   (swap! server-state update :clients conj ch)
                   (println "WebSocket client connected. Total:" (count (:clients @server-state))))
     :on-close   (fn [ch _status]
                   (swap! server-state update :clients disj ch)
                   (println "WebSocket client disconnected. Total:" (count (:clients @server-state))))
     :on-receive (fn [ch data]
                   (if (string? data)
                     (handle-text-message ch data on-audio-received)
                     (handle-binary-message ch data on-audio-received)))}))

;; --- Server lifecycle ---

(defn start-server!
  "Starts the HTTP + WebSocket server.
   `on-audio-received` is called with {:audio-id :audio-file :web-speech-text :format}
   whenever audio arrives from a phone client."
  [{:keys [port public-dir on-audio-received]
    :or   {port 8000
           public-dir "public"}}]
  (let [;; CORS headers so the browser on :8000 (shadow-cljs) can reach :8001 (this server)
        ;; See: https://developer.mozilla.org/en-US/docs/Web/HTTP/CORS
        cors-headers {"Access-Control-Allow-Origin" "*"
                      "Access-Control-Allow-Methods" "GET, POST, OPTIONS"
                      "Access-Control-Allow-Headers" "Content-Type"}
        handler (fn [request]
                  (if (= :options (:request-method request))
                    {:status 204 :headers cors-headers}
                    (if (= "/ws" (:uri request))
                      (ws-handler request on-audio-received)
                      ;; All other routes serve from the record/dashboard SPA
                      (let [response (serve-static public-dir request)]
                        (update response :headers merge cors-headers)))))
        server (http/run-server handler {:port port})]
    (swap! server-state assoc :server server)
    (println (str "Voice Relay server started on http://0.0.0.0:" port))
    (println (str "  Phone:     http://<your-ip>:" port "/record"))
    (println (str "  Dashboard: http://localhost:" port "/dashboard"))
    server))

(m/=> start-server!
      [:=> [:cat [:map
                  [:port {:optional true} :int]
                  [:public-dir {:optional true} :string]
                  [:on-audio-received {:optional true} [:=> [:cat :any] :any]]]]
       :any])

(defn stop-server!
  "Stops the server and disconnects all clients."
  []
  (when-let [server (:server @server-state)]
    (server) ;; http-kit returns a stop fn
    (swap! server-state assoc :server nil :clients #{})
    (println "Server stopped.")))

(m/=> stop-server! [:=> [:cat] :any])

;; ---- REPL Examples ----
(comment
  ;; Start the server with a simple audio handler
  (start-server!
    {:port 8000
     :public-dir "public"
     :on-audio-received (fn [{:keys [audio-id audio-file web-speech-text]}]
                          (println "Received audio:" audio-id audio-file)
                          (println "Web Speech text:" web-speech-text))})

  ;; Stop the server
  (stop-server!)

  ;; Broadcast a test message to all dashboards
  (broadcast! {:type :transcript
               :text "Hello from the server!"
               :timestamp (System/currentTimeMillis)})
  )

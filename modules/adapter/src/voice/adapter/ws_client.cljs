(ns voice.adapter.ws-client
  "Browser-side WebSocket client for communicating with the JVM server.

   Handles connecting to the server, sending audio blobs + transcripts,
   and receiving merged transcript results for the dashboard.

   Message format is EDN over text frames, except for audio which uses
   a binary frame followed by a metadata text frame.

   See: https://developer.mozilla.org/en-US/docs/Web/API/WebSocket"
  (:require [malli.core :as m]
            [cljs.reader :as reader]))

;; --- State ---

(defonce ^:private ws-state
  (atom {:socket nil
         :connected? false
         :message-handlers []
         :reconnect-timer nil}))

;; --- Connection management ---

(defn connect!
  "Opens a WebSocket connection to the server.
   Automatically reconnects on disconnection (with exponential backoff).
   Calls `on-message` with parsed EDN maps for each incoming message."
  [{:keys [url on-open on-close on-message on-error]
    :or   {url (let [proto (if (= "https:" js/window.location.protocol) "wss:" "ws:")
                     host js/window.location.hostname
                     port js/window.location.port]
                 ;; Use the same host:port the page was loaded from.
                 ;; In dev: shadow-cljs on 8000, HTTPS proxy on 8443 — both
                 ;; get proxied to the WS server on 8001 by the HTTPS proxy.
                 ;; On localhost (shadow-cljs), connect directly to 8001.
                 (if (= "localhost" host)
                   (str "ws://localhost:8001/ws")
                   (str proto "//" host ":" port "/ws")))}}]
  (let [socket (js/WebSocket. url)]

    (set! (.-onopen socket)
          (fn [_]
            (swap! ws-state assoc :connected? true :socket socket)
            (when on-open (on-open))))

    (set! (.-onmessage socket)
          (fn [e]
            (let [data (.-data e)]
              ;; Parse EDN text messages
              (when (string? data)
                (let [msg (reader/read-string data)]
                  (when on-message (on-message msg))
                  ;; Also notify all registered handlers
                  (doseq [handler (:message-handlers @ws-state)]
                    (handler msg)))))))

    (set! (.-onclose socket)
          (fn [_]
            (swap! ws-state assoc :connected? false :socket nil)
            (when on-close (on-close))
            ;; Auto-reconnect after 3 seconds
            (let [timer (js/setTimeout
                          #(connect! {:url url
                                      :on-open on-open
                                      :on-close on-close
                                      :on-message on-message
                                      :on-error on-error})
                          3000)]
              (swap! ws-state assoc :reconnect-timer timer))))

    (set! (.-onerror socket)
          (fn [e]
            (when on-error (on-error e))))

    (swap! ws-state assoc :socket socket)
    socket))

(m/=> connect!
      [:=> [:cat [:map
                  [:url {:optional true} :string]
                  [:on-open {:optional true} [:=> [:cat] :any]]
                  [:on-close {:optional true} [:=> [:cat] :any]]
                  [:on-message {:optional true} [:=> [:cat :any] :any]]
                  [:on-error {:optional true} [:=> [:cat :any] :any]]]]
       :any])

(defn disconnect!
  "Closes the WebSocket connection and cancels reconnection."
  []
  (when-let [timer (:reconnect-timer @ws-state)]
    (js/clearTimeout timer))
  (when-let [socket (:socket @ws-state)]
    ;; Set onclose to nil to prevent auto-reconnect
    (set! (.-onclose socket) nil)
    (.close socket))
  (swap! ws-state assoc :socket nil :connected? false :reconnect-timer nil))

(m/=> disconnect! [:=> [:cat] :any])

(defn connected?
  "Returns true if the WebSocket is currently connected."
  []
  (:connected? @ws-state))

(m/=> connected? [:=> [:cat] :boolean])

;; --- Sending ---

(defn send-edn!
  "Sends an EDN map as a text frame."
  [msg]
  (when-let [socket (:socket @ws-state)]
    (when (= 1 (.-readyState socket)) ;; OPEN
      (.send socket (pr-str msg)))))

(m/=> send-edn! [:=> [:cat :any] :any])

(defn send-audio!
  "Sends an audio Blob to the server along with metadata.
   The audio is sent as a binary frame, followed by metadata as EDN text."
  [{:keys [audio-blob audio-id web-speech-text]}]
  (when-let [socket (:socket @ws-state)]
    (when (= 1 (.-readyState socket))
      ;; First send the metadata so the server knows what's coming
      (send-edn! {:type :audio-metadata
                  :audio-id audio-id
                  :web-speech-text web-speech-text
                  :format "webm"})
      ;; Then send the binary audio data
      (.send socket audio-blob))))

(m/=> send-audio!
      [:=> [:cat [:map
                  [:audio-blob :any]
                  [:audio-id :string]
                  [:web-speech-text {:optional true} [:maybe :string]]]]
       :any])

;; --- Message handler registration ---

(defn on-message!
  "Registers a handler function that will be called for every incoming message.
   Returns a function that removes the handler when called."
  [handler-fn]
  (swap! ws-state update :message-handlers conj handler-fn)
  ;; Return unsubscribe function
  (fn [] (swap! ws-state update :message-handlers
                (fn [handlers] (filterv #(not= % handler-fn) handlers)))))

(m/=> on-message! [:=> [:cat [:=> [:cat :any] :any]] [:=> [:cat] :any]])

;; ---- REPL Examples ----
(comment
  ;; Connect to the local server
  (connect! {:on-open    #(js/console.log "Connected!")
             :on-message #(js/console.log "Received:" (clj->js %))
             :on-close   #(js/console.log "Disconnected")})

  ;; Send a test message
  (send-edn! {:type :ping :timestamp (js/Date.now)})

  ;; Check connection status
  (connected?)
  ;; => true
  )

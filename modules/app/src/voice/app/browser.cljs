(ns voice.app.browser
  "Browser entry point for the Voice Relay PWA.

   Two views, determined by URL hash:
   - #/record   — Phone view: record audio, show live transcript, send to server
   - #/dashboard — Desktop view: real-time feed of transcripts with copy buttons

   Uses plain DOM manipulation (no React/Reagent) for zero dependencies.
   The UI rebuilds on state changes via a simple render loop."
  (:require [voice.adapter.audio-recorder :as recorder]
            [voice.adapter.ws-client :as ws]
            [voice.adapter.transcript-store :as store]
            [voice.core.transcription :as tx]
            [clojure.string :as str]))

;; --- App state ---

(defonce ^:private app-state
  (atom {:view :record          ;; :record or :dashboard
         :recording? false
         :connected? false
         :interim-text ""
         :final-text ""
         :speech-status :idle   ;; :idle :listening :error
         :server-text nil       ;; Whisper result from server
         :transcripts []        ;; List of transcript messages for dashboard
         :error nil}))

;; --- Utility ---

(defn- $ [selector]
  (.querySelector js/document selector))

(defn- create-el [tag attrs & children]
  (let [el (.createElement js/document tag)]
    (doseq [[k v] attrs]
      (case k
        :class (set! (.-className el) v)
        :id (set! (.-id el) v)
        :onclick (set! (.-onclick el) v)
        :style (set! (.-style (.-cssText el)) v)
        (.setAttribute el (name k) v)))
    (doseq [child children]
      (when child
        (if (string? child)
          (.appendChild el (.createTextNode js/document child))
          (.appendChild el child))))
    el))

(defn- set-html! [selector html]
  (when-let [el ($ selector)]
    (set! (.-innerHTML el) html)))

(defn- generate-id []
  (str "v-" (random-uuid)))

;; --- Record View ---

(defn- render-record-view []
  (let [{:keys [recording? connected? interim-text final-text
                speech-status server-text error]} @app-state]
    (set-html! "#app"
      (str
        "<div class='view record-view'>"
        "<h1>Voice Relay</h1>"
        "<div class='status'>"
        (if connected?
          "<span class='dot green'></span> Connected"
          "<span class='dot red'></span> Disconnected")
        "</div>"

        ;; Record button
        "<button class='record-btn "
        (when recording? "recording")
        "' id='record-btn'>"
        (if recording? "Stop" "Record")
        "</button>"

        ;; Speech recognition status
        (when recording?
          (str "<div class='speech-status'>"
               (case speech-status
                 :listening "<span class='dot green'></span> Listening..."
                 :error     "<span class='dot red'></span> Speech API unavailable — audio will be sent to Whisper"
                 "")
               "</div>"))

        ;; Live transcript display
        "<div class='transcript-box'>"
        "<div class='label'>Live Transcript</div>"
        "<div class='transcript-text'>"
        (when (seq final-text)
          (str "<span class='final'>" final-text "</span> "))
        (when (seq interim-text)
          (str "<span class='interim'>" interim-text "</span>"))
        (when (and (empty? final-text) (empty? interim-text) (not recording?))
          "<span class='placeholder'>Tap record and start speaking...</span>")
        (when (and recording? (empty? final-text) (empty? interim-text))
          "<span class='placeholder'>Listening...</span>")
        "</div>"
        "</div>"

        ;; Server transcript (Whisper result)
        (when (seq server-text)
          (str "<div class='transcript-box'>"
               "<div class='label'>Server Transcript (Whisper)</div>"
               "<div class='transcript-text'>"
               "<span class='final'>" server-text "</span>"
               "</div>"
               "</div>"))

        ;; Error display
        (when error
          (str "<div class='error'>" error "</div>"))

        "</div>"))

    ;; Attach record button handler
    (when-let [btn ($ "#record-btn")]
      (set! (.-onclick btn)
            (fn [_]
              (if (:recording? @app-state)
                (stop-recording!)
                (start-recording!)))))))

(defn- start-recording! []
  (swap! app-state assoc
         :recording? true :final-text "" :interim-text ""
         :speech-status :idle :server-text nil :error nil)
  (render-record-view)

  ;; Start audio recording
  (-> (recorder/start-recording! (fn [_chunk] nil))
      (.then (fn [_] (js/console.log "Recording started")))
      (.catch (fn [e]
                (swap! app-state assoc :recording? false
                       :error (str "Mic access denied: " (.-message e)))
                (render-record-view))))

  ;; Start speech recognition
  (recorder/start-speech-recognition!
    {:on-interim (fn [text]
                   (swap! app-state assoc :interim-text text :speech-status :listening)
                   (render-record-view))
     :on-final   (fn [text]
                   (swap! app-state update :final-text #(str % text " "))
                   (swap! app-state assoc :interim-text "" :speech-status :listening)
                   (render-record-view))
     :on-error   (fn [err]
                   (js/console.warn "Speech recognition error:" err)
                   (swap! app-state assoc :speech-status :error)
                   (render-record-view))}))

(defn- stop-recording! []
  (swap! app-state assoc :recording? false)
  (render-record-view)

  ;; Get final speech text
  (let [speech-text (recorder/stop-speech-recognition!)
        final (str (:final-text @app-state) speech-text)
        audio-id (generate-id)]

    ;; Stop audio recording and send to server
    (-> (recorder/stop-recording!)
        (.then (fn [audio-blob]
                 (js/console.log "Audio recorded:" (.-size audio-blob) "bytes")
                 ;; Send audio + transcript to server via WebSocket
                 (ws/send-audio!
                   {:audio-blob audio-blob
                    :audio-id audio-id
                    :web-speech-text final})
                 ;; Also save locally
                 (let [msg (tx/build-transcript-message
                             {:id (generate-id)
                              :audio-id audio-id
                              :web-speech-text final
                              :whisper-text nil
                              :created-at (js/Date.now)})]
                   (store/save-transcript! "local" msg)
                   (swap! app-state assoc :final-text (:merged-text msg))
                   (render-record-view))))
        (.catch (fn [e]
                  (swap! app-state assoc :error (str "Recording error: " (.-message e)))
                  (render-record-view))))))

;; --- Dashboard View ---

(defn- copy-to-clipboard! [text]
  (-> (js/navigator.clipboard.writeText text)
      (.then #(js/console.log "Copied to clipboard"))
      (.catch #(js/console.error "Clipboard error:" %))))

(defn- render-dashboard-view []
  (let [{:keys [connected? transcripts]} @app-state]
    (set-html! "#app"
      (str
        "<div class='view dashboard-view'>"
        "<h1>Voice Relay Dashboard</h1>"
        "<div class='status'>"
        (if connected?
          "<span class='dot green'></span> Connected — listening for transcripts"
          "<span class='dot red'></span> Disconnected — reconnecting...")
        "</div>"

        ;; Transcript feed
        "<div class='transcript-feed'>"
        (if (empty? transcripts)
          "<div class='empty'>No transcripts yet. Start recording on your phone.</div>"
          (str/join ""
            (map-indexed
              (fn [idx msg]
                (str "<div class='transcript-card' id='card-" idx "'>"
                     "<div class='merged-text'>" (:merged-text msg) "</div>"
                     "<div class='meta'>"
                     "<span class='time'>" (js/Date. (:created-at msg)) "</span>"
                     (when (:web-speech-text msg)
                       (str " | <span class='source'>Web Speech: "
                            (subs (or (:web-speech-text msg) "") 0
                                  (min 50 (count (or (:web-speech-text msg) ""))))
                            (when (> (count (or (:web-speech-text msg) "")) 50) "...")
                            "</span>"))
                     (when (:whisper-text msg)
                       (str " | <span class='source'>Whisper: "
                            (subs (or (:whisper-text msg) "") 0
                                  (min 50 (count (or (:whisper-text msg) ""))))
                            (when (> (count (or (:whisper-text msg) "")) 50) "...")
                            "</span>"))
                     "</div>"
                     "<button class='copy-btn' id='copy-" idx "'>Copy</button>"
                     "</div>"))
              transcripts)))
        "</div>"
        "</div>"))

    ;; Attach copy handlers
    (doseq [[idx msg] (map-indexed vector (:transcripts @app-state))]
      (when-let [btn ($ (str "#copy-" idx))]
        (set! (.-onclick btn)
              (fn [_] (copy-to-clipboard! (:merged-text msg))))))))

;; --- WebSocket connection ---

(defn- connect-ws! []
  (ws/connect!
    {:on-open    (fn []
                   (swap! app-state assoc :connected? true)
                   (render!))
     :on-close   (fn []
                   (swap! app-state assoc :connected? false)
                   (render!))
     :on-message (fn [msg]
                   (when (= :transcript (:type msg))
                     (let [transcript (:message msg)]
                       ;; Update dashboard feed
                       (swap! app-state update :transcripts
                              #(into [transcript] %))
                       (store/save-transcript! "dashboard" transcript)
                       ;; Also update record view with the server's Whisper result
                       (swap! app-state assoc :server-text (:merged-text transcript))
                       (render!))))
     :on-error   (fn [_]
                   (swap! app-state assoc :connected? false))}))

;; --- Routing ---

(defn- current-view []
  (let [hash (.-hash js/window.location)]
    (cond
      (str/includes? hash "dashboard") :dashboard
      (str/includes? hash "record")    :record
      :else                            :record)))

(defn- render! []
  (let [view (current-view)]
    (swap! app-state assoc :view view)
    (case view
      :record    (render-record-view)
      :dashboard (render-dashboard-view))))

;; --- Init ---

(defn ^:export init
  "Called by shadow-cljs on page load. Sets up routing and WebSocket."
  []
  (js/console.log "Voice Relay PWA starting...")

  ;; Listen for hash changes (navigation between views)
  (.addEventListener js/window "hashchange" (fn [_] (render!)))

  ;; Connect WebSocket
  (connect-ws!)

  ;; Initial render
  (render!)

  (js/console.log "Voice Relay ready."))

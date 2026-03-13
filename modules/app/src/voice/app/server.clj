(ns voice.app.server
  "Application entry point for the JVM server.

   Wires together the WebSocket server, whisper.cpp transcription,
   and transcript storage into a complete pipeline:

   Phone audio → whisper.cpp → merge with Web Speech → broadcast to dashboard

   Start with: clojure -M:server"
  (:require [voice.adapter.ws-server :as ws]
            [voice.adapter.whisper :as whisper]
            [voice.adapter.transcript-store :as store]
            [voice.adapter.desktop :as desktop]
            [voice.core.transcription :as tx]))

(def ^:private config
  {:port (or (some-> (System/getenv "PORT") Integer/parseInt) 8001)
   :public-dir "public"
   :store-dir ".voice-data"
   :whisper (merge whisper/default-config {})})

(defn- handle-audio
  "Called when audio arrives from a phone client.
   Runs whisper.cpp, merges transcripts, stores, and broadcasts."
  [{:keys [audio-id audio-file web-speech-text]}]
  (println (str "Processing audio: " audio-id))

  ;; Run whisper.cpp transcription (may take a few seconds)
  (let [whisper-result (whisper/transcribe!
                         {:audio-file audio-file
                          :config (:whisper config)})
        whisper-text (when-not (:error whisper-result)
                       (:text whisper-result))

        ;; Build the merged transcript message
        message (tx/build-transcript-message
                  {:id (str "msg-" (System/currentTimeMillis))
                   :audio-id audio-id
                   :web-speech-text web-speech-text
                   :whisper-text whisper-text
                   :created-at (System/currentTimeMillis)})]

    (when (:error whisper-result)
      (println "Whisper error:" (:error whisper-result)))

    ;; Store the transcript
    (store/save-transcript! (:store-dir config) message)

    ;; Broadcast to all connected dashboards
    (ws/broadcast! {:type :transcript :message message})

    ;; Desktop integration: notify, clipboard, and type at cursor
    (let [text (:merged-text message)]
      (when (seq text)
        ;; 1. System notification
        (desktop/notify! "Voice Relay" text)
        ;; 2. Copy to clipboard
        (desktop/copy-to-clipboard! text)
        ;; 3. Type at current cursor position (Cmd+V paste)
        (desktop/type-at-cursor! text)))

    (println (str "Broadcast transcript: " (:merged-text message)))))

(defn start!
  "Starts the Voice Relay server."
  []
  (let [status (whisper/available? (:whisper config))]
    (println "System check:")
    (println "  whisper-cpp:" (if (:whisper-bin-found? status) "found" "NOT FOUND"))
    (println "  model:"      (if (:model-found? status) "found" "NOT FOUND"))
    (println "  ffmpeg:"     (if (:ffmpeg-found? status) "found" "NOT FOUND"))
    (when-not (:whisper-bin-found? status)
      (println "  Warning: whisper.cpp not found. Only Web Speech API transcripts will work."))
    (println ""))
  (ws/start-server!
    {:port (:port config)
     :public-dir (:public-dir config)
     :on-audio-received handle-audio}))

(defn stop!
  "Stops the Voice Relay server."
  []
  (ws/stop-server!))

(defn -main
  "Entry point for `clojure -M:server`."
  [& _args]
  (start!)
  ;; Keep the JVM alive
  @(promise))

;; ---- REPL Examples ----
(comment
  (start!)
  (stop!)

  ;; Check whisper availability
  (whisper/available?)
  )

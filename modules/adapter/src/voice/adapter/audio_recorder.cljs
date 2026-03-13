(ns voice.adapter.audio-recorder
  "Browser-side audio recording and Web Speech API transcription.

   Uses MediaRecorder for audio capture and SpeechRecognition for
   live transcription. Both are standard Web APIs — no dependencies needed.

   See: https://developer.mozilla.org/en-US/docs/Web/API/MediaRecorder
   See: https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition"
  (:require [malli.core :as m]
            [clojure.string :as str]))

;; --- State ---

(defonce ^:private recorder-state
  (atom {:media-recorder nil
         :audio-chunks []
         :speech-recognition nil
         :interim-text ""
         :final-text ""}))

;; --- MediaRecorder (audio capture) ---

(defn start-recording!
  "Starts recording audio from the user's microphone.
   Returns a promise that resolves when recording begins.
   Audio is captured as webm/opus chunks.

   See: https://developer.mozilla.org/en-US/docs/Web/API/MediaDevices/getUserMedia"
  [on-chunk-cb]
  (if-not js/navigator.mediaDevices
    ;; mediaDevices is undefined when page is served over plain HTTP (not localhost).
    ;; Browsers require a "secure context" (HTTPS or localhost) for mic access.
    ;; See: https://developer.mozilla.org/en-US/docs/Web/API/MediaDevices/getUserMedia#security
    (js/Promise.reject
      (js/Error. "Microphone requires HTTPS. Access this page via https:// or localhost."))
    (-> (js/navigator.mediaDevices.getUserMedia #js {:audio true})
        (.then
          (fn [stream]
            (let [recorder (js/MediaRecorder. stream #js {:mimeType "audio/webm;codecs=opus"})]
              (set! (.-ondataavailable recorder)
                    (fn [e]
                      (when (> (.-size (.-data e)) 0)
                        (swap! recorder-state update :audio-chunks conj (.-data e))
                        (when on-chunk-cb (on-chunk-cb (.-data e))))))
              ;; Collect data every 1 second for streaming
              (.start recorder 1000)
              (swap! recorder-state assoc :media-recorder recorder)
              recorder))))))


(m/=> start-recording! [:=> [:cat [:=> [:cat :any] :any]] :any])

(defn stop-recording!
  "Stops recording and returns a promise that resolves to an audio Blob.
   Also stops all microphone tracks to release the device."
  []
  (js/Promise.
    (fn [resolve _reject]
      (let [recorder (:media-recorder @recorder-state)]
        (when recorder
          (set! (.-onstop recorder)
                (fn [_]
                  (let [chunks (:audio-chunks @recorder-state)
                        blob (js/Blob. (clj->js chunks) #js {:type "audio/webm;codecs=opus"})]
                    ;; Stop mic tracks to release the device indicator
                    (doseq [track (.getTracks (.-stream recorder))]
                      (.stop track))
                    (swap! recorder-state assoc
                           :audio-chunks []
                           :media-recorder nil)
                    (resolve blob))))
          (.stop recorder))))))

(m/=> stop-recording! [:=> [:cat] :any])

;; --- SpeechRecognition (live transcription) ---

(defn start-speech-recognition!
  "Starts the Web Speech API for live transcription.
   Calls `on-interim` with partial results and `on-final` with completed sentences.

   Note: Web Speech API requires an internet connection on most browsers
   as recognition happens server-side (Google/Apple servers).

   See: https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition"
  [{:keys [on-interim on-final on-error lang]
    :or   {lang "en-US"}}]
  (let [SpeechRecognition (or js/window.SpeechRecognition
                              js/window.webkitSpeechRecognition)]
    (if-not SpeechRecognition
      (when on-error (on-error "SpeechRecognition not supported in this browser"))
      (let [recognition (SpeechRecognition.)]
        (set! (.-continuous recognition) true)
        (set! (.-interimResults recognition) true)
        (set! (.-lang recognition) lang)
        (set! (.-maxAlternatives recognition) 1)

        (set! (.-onresult recognition)
              (fn [e]
                (let [results (.-results e)
                      len (.-length results)]
                  (loop [i 0
                         interim ""
                         final ""]
                    (if (< i len)
                      (let [result (aget results i)
                            text (.-transcript (aget result 0))]
                        (if (.-isFinal result)
                          (recur (inc i) interim (str final text " "))
                          (recur (inc i) (str interim text) final)))
                      (do
                        (swap! recorder-state assoc
                               :interim-text interim
                               :final-text (str (:final-text @recorder-state) final))
                        (when (and on-interim (seq interim))
                          (on-interim interim))
                        (when (and on-final (seq final))
                          (on-final (str/trim final)))))))))

        (set! (.-onerror recognition)
              (fn [e]
                (let [error (.-error e)]
                  ;; "network" error is expected over self-signed HTTPS —
                  ;; Web Speech API needs a trusted cert to reach Google's servers.
                  ;; Stop retrying to avoid error spam.
                  ;; See: https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition/error_event
                  (when (= "network" error)
                    (swap! recorder-state assoc :speech-recognition nil))
                  (when on-error (on-error error)))))

        ;; Auto-restart on end (browser stops recognition after silence)
        (set! (.-onend recognition)
              (fn [_]
                (when (:speech-recognition @recorder-state)
                  ;; Still active — restart after browser's auto-stop
                  (.start recognition))))

        (.start recognition)
        (swap! recorder-state assoc :speech-recognition recognition)
        recognition))))

(m/=> start-speech-recognition!
      [:=> [:cat [:map
                  [:on-interim {:optional true} [:=> [:cat :string] :any]]
                  [:on-final {:optional true} [:=> [:cat :string] :any]]
                  [:on-error {:optional true} [:=> [:cat :string] :any]]
                  [:lang {:optional true} :string]]]
       :any])

(defn stop-speech-recognition!
  "Stops the Web Speech API recognition.
   Returns the accumulated final transcript text."
  []
  (let [recognition (:speech-recognition @recorder-state)
        final-text (:final-text @recorder-state)]
    (when recognition
      (swap! recorder-state assoc :speech-recognition nil)
      (.stop recognition))
    (let [text final-text]
      (swap! recorder-state assoc :final-text "" :interim-text "")
      text)))

(m/=> stop-speech-recognition! [:=> [:cat] :string])

(defn get-interim-text
  "Returns the current interim (not yet finalized) speech text."
  []
  (:interim-text @recorder-state))

(m/=> get-interim-text [:=> [:cat] :string])

;; ---- REPL Examples ----
(comment
  ;; Start recording audio + speech recognition simultaneously
  (start-recording! (fn [chunk] (js/console.log "chunk:" (.-size chunk))))
  (start-speech-recognition!
    {:on-interim (fn [text] (js/console.log "interim:" text))
     :on-final   (fn [text] (js/console.log "FINAL:" text))
     :on-error   (fn [err] (js/console.error "speech error:" err))})

  ;; Stop both and get results
  (-> (stop-recording!)
      (.then (fn [blob] (js/console.log "audio blob:" (.-size blob) "bytes"))))
  (stop-speech-recognition!)
  ;; => "the accumulated final transcript text"
  )

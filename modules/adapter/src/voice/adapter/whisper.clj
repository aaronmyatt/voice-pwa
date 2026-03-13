(ns voice.adapter.whisper
  "JVM adapter for local speech transcription via whisper.cpp.

   Shells out to the whisper-cli binary, which must be installed separately.
   Supports any GGML model file (base, small, medium, large).

   Install whisper.cpp:
     macOS: brew install whisper-cpp
     Linux: build from source — https://github.com/ggml-org/whisper.cpp
     Or:    bb whisper:install (downloads pre-built binary)

   Download a model:
     bb whisper:model
     Or: curl -L -o models/ggml-base.en.bin \\
           https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en.bin

   See: https://github.com/ggml-org/whisper.cpp"
  (:require [malli.core :as m]
            [clojure.java.io :as io]
            [clojure.java.shell :refer [sh]]
            [clojure.string :as str]))

;; --- Configuration ---

(def ^:private candidate-bins
  "Possible binary names/paths for whisper.cpp, in preference order.
   Homebrew (macOS) installs as `whisper-cli`.
   See: https://github.com/ggml-org/whisper.cpp#installing-with-homebrew"
  ["whisper-cli"
   "whisper-cpp"
   "whisper"
   "/opt/homebrew/bin/whisper-cli"
   "/opt/homebrew/bin/whisper-cpp"
   "/usr/local/bin/whisper-cli"
   "/usr/local/bin/whisper-cpp"])

(defn find-whisper-bin
  "Scans candidate names and paths for an executable whisper binary.
   Returns the first one found, or nil."
  []
  (let [found (first (filter (fn [bin]
                               (let [result (sh "sh" "-c" (str "command -v " bin " 2>/dev/null"))]
                                 (zero? (:exit result))))
                             candidate-bins))]
    (println (str "  whisper binary scan: " (if found (str "found → " found) "none found")))
    found))

(def default-config
  "Default whisper.cpp configuration.
   Override via the config map passed to `transcribe!`."
  {:whisper-bin (or (find-whisper-bin) "whisper-cli")      ;; CLI binary name/path
   :model-path "models/ggml-medium.en.bin"                 ;; GGML model file (medium = much better accuracy)
   :language "en"                                           ;; Language code
   :threads 4                                               ;; CPU threads
   ;; Initial prompt biases the decoder toward expected vocabulary.
   ;; Whisper uses this as "previous context" so it knows these words exist.
   ;; See: https://github.com/ggml-org/whisper.cpp/tree/master/examples/main#initial-prompt
   :initial-prompt "Claude, Anthropic, transcript, dictation, message"
   :output-format :txt})                                    ;; Output format

;; --- Audio conversion ---

(defn- convert-to-wav
  "Converts an audio file to 16kHz mono WAV (required by whisper.cpp).
   Returns the path to the converted WAV file.

   See: https://github.com/ggml-org/whisper.cpp#quick-start"
  [input-path]
  (let [output-path (str input-path ".wav")
        result (sh "ffmpeg" "-y" "-i" input-path
                   "-ar" "16000" "-ac" "1" "-c:a" "pcm_s16le"
                   output-path)]
    (if (zero? (:exit result))
      output-path
      (throw (ex-info "ffmpeg conversion failed"
                      {:input input-path
                       :stderr (:err result)})))))

;; --- Transcription ---

(defn transcribe!
  "Transcribes an audio file using the local whisper.cpp binary.
   Returns {:text \"...\" :duration-ms N} or {:error \"...\"}.

   The audio file is first converted to 16kHz WAV via ffmpeg."
  [{:keys [audio-file config]
    :or   {config default-config}}]
  (let [{:keys [whisper-bin model-path language threads initial-prompt]} (merge default-config config)]
    ;; Check prerequisites
    (cond
      (not (.exists (io/file audio-file)))
      {:error (str "Audio file not found: " audio-file)}

      (not (.exists (io/file model-path)))
      {:error (str "Whisper model not found: " model-path
                   ". Run: bb whisper:model")}

      :else
      (try
        (let [wav-path (convert-to-wav audio-file)
              start-time (System/currentTimeMillis)
              result (apply sh whisper-bin
                           "-m" model-path
                           "-l" language
                           "-t" (str threads)
                           "--no-timestamps"
                           (concat
                             (when (seq initial-prompt)
                               ["--prompt" initial-prompt])
                             ["-f" wav-path]))
              duration-ms (- (System/currentTimeMillis) start-time)]
          ;; Clean up temp WAV
          (io/delete-file wav-path true)
          (if (zero? (:exit result))
            {:text (str/trim (:out result))
             :duration-ms duration-ms}
            {:error (str "whisper-cpp failed: " (:err result))}))
        (catch Exception e
          {:error (str "Transcription error: " (.getMessage e))})))))

(m/=> transcribe!
      [:=> [:cat [:map
                  [:audio-file :string]
                  [:config {:optional true} [:map
                                             [:whisper-bin {:optional true} :string]
                                             [:model-path {:optional true} :string]
                                             [:language {:optional true} :string]
                                             [:threads {:optional true} :int]]]]]
       [:or
        [:map [:text :string] [:duration-ms :int]]
        [:map [:error :string]]]])

(defn available?
  "Checks if whisper.cpp and a model file are available on this system."
  ([] (available? default-config))
  ([config]
   (let [{:keys [whisper-bin model-path]} (merge default-config config)
         bin-check (sh "which" whisper-bin)]
     {:whisper-bin-found? (zero? (:exit bin-check))
      :model-found? (.exists (io/file model-path))
      :ffmpeg-found? (zero? (:exit (sh "which" "ffmpeg")))})))

(m/=> available?
      [:=> [:cat] [:map
                   [:whisper-bin-found? :boolean]
                   [:model-found? :boolean]
                   [:ffmpeg-found? :boolean]]])

;; ---- REPL Examples ----
(comment
  ;; Check if whisper.cpp is available
  (available?)
  ;; => {:whisper-bin-found? true, :model-found? true, :ffmpeg-found? true}

  ;; Transcribe an audio file
  (transcribe! {:audio-file "/tmp/voice-recording.webm"})
  ;; => {:text "Hello, this is a test recording.", :duration-ms 1234}

  ;; Transcribe with a custom model
  (transcribe! {:audio-file "/tmp/voice-recording.webm"
                :config {:model-path "models/ggml-large-v3.bin"
                         :threads 8}})
  )

(ns voice.adapter.transcript-store
  "JVM-side transcript persistence using EDN files.
   Same public API as the CLJS version (atom-backed).

   Stores each transcript message as an EDN file in a directory."
  (:require [malli.core :as m]
            [clojure.java.io :as io]
            [clojure.edn :as edn]
            [voice.core.schemas :as schemas]))

(defn- transcript-dir [store-dir]
  (io/file store-dir "transcripts"))

(defn- transcript-file [store-dir id]
  (io/file (transcript-dir store-dir) (str id ".edn")))

(defn save-transcript!
  "Persists a transcript message to disk as EDN."
  [store-dir transcript]
  (let [dir (transcript-dir store-dir)]
    (.mkdirs dir)
    (spit (transcript-file store-dir (:id transcript))
          (pr-str transcript))
    transcript))

(m/=> save-transcript!
      [:=> [:cat :string schemas/TranscriptMessage] schemas/TranscriptMessage])

(defn load-transcript
  "Loads a transcript message by ID. Returns nil if not found."
  [store-dir id]
  (let [f (transcript-file store-dir id)]
    (when (.exists f)
      (edn/read-string (slurp f)))))

(m/=> load-transcript
      [:=> [:cat :string :string] [:maybe schemas/TranscriptMessage]])

(defn list-transcripts
  "Lists all transcript messages, sorted by created-at descending (newest first)."
  [store-dir]
  (let [dir (transcript-dir store-dir)]
    (if (.exists dir)
      (->> (.listFiles dir)
           (filter #(.endsWith (.getName %) ".edn"))
           (map #(edn/read-string (slurp %)))
           (sort-by :created-at >)
           vec)
      [])))

(m/=> list-transcripts
      [:=> [:cat :string] [:vector schemas/TranscriptMessage]])

;; ---- REPL Examples ----
(comment
  (save-transcript! "/tmp/voice-store"
                    {:id "t1" :audio-id "a1"
                     :web-speech-text "hello" :whisper-text "Hello."
                     :merged-text "Hello." :created-at 1710000000000})

  (load-transcript "/tmp/voice-store" "t1")

  (list-transcripts "/tmp/voice-store")
  )

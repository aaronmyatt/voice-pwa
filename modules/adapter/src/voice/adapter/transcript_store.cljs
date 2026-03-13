(ns voice.adapter.transcript-store
  "Browser-side transcript persistence using an atom.
   Same public API as the JVM version (file-backed).

   Stores transcript messages in memory — resets on page reload."
  (:require [malli.core :as m]
            [voice.core.schemas :as schemas]))

(defonce ^:private stores (atom {}))

(defn save-transcript!
  "Persists a transcript message to the in-memory store."
  [store-key transcript]
  (swap! stores assoc-in [store-key (:id transcript)] transcript)
  transcript)

(m/=> save-transcript!
      [:=> [:cat :string schemas/TranscriptMessage] schemas/TranscriptMessage])

(defn load-transcript
  "Loads a transcript message by ID. Returns nil if not found."
  [store-key id]
  (get-in @stores [store-key id]))

(m/=> load-transcript
      [:=> [:cat :string :string] [:maybe schemas/TranscriptMessage]])

(defn list-transcripts
  "Lists all transcript messages, sorted by created-at descending (newest first)."
  [store-key]
  (->> (vals (get @stores store-key {}))
       (sort-by :created-at >)
       vec))

(m/=> list-transcripts
      [:=> [:cat :string] [:vector schemas/TranscriptMessage]])

(defn clear-store!
  "Removes all transcripts for a given store key."
  [store-key]
  (swap! stores dissoc store-key)
  nil)

(m/=> clear-store! [:=> [:cat :string] :any])

;; ---- REPL Examples ----
(comment
  (save-transcript! "demo"
                    {:id "t1" :audio-id "a1"
                     :web-speech-text "hello" :whisper-text "Hello."
                     :merged-text "Hello." :created-at 1710000000000})

  (load-transcript "demo" "t1")
  (list-transcripts "demo")
  (clear-store! "demo")
  )

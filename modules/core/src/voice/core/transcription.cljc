(ns voice.core.transcription
  "Pure functions for comparing, merging, and formatting transcripts.

   This module contains no side effects — it operates on plain data.
   The merge strategy is intentionally simple: pick the best transcript
   based on heuristics, or combine them. An LLM-based merge can be
   layered on top via the App layer."
  (:require [malli.core :as m]
            [clojure.string :as str]
            [clojure.set :as cset]
            [voice.core.schemas :as schemas]
            [voice.schemas.common :as common]))

;; --- Utility ---

(defn- word-count
  "Count words in a string by splitting on whitespace."
  [s]
  (if (str/blank? s)
    0
    (count (str/split (str/trim s) #"\s+"))))

(defn- bigram-set
  "Returns a set of character bigrams for a string.
   Used for Dice coefficient similarity.
   See: https://en.wikipedia.org/wiki/S%C3%B8rensen%E2%80%93Dice_coefficient"
  [s]
  (let [normalized (str/lower-case (str/trim s))]
    (if (< (count normalized) 2)
      #{}
      (into #{} (map #(subs normalized % (+ % 2))
                     (range (dec (count normalized))))))))

;; --- Public API ---

(defn compare-transcripts
  "Compares two transcript texts using Dice coefficient similarity.
   Returns a map with similarity score (0.0-1.0) and word count difference."
  [web-speech-text whisper-text]
  (let [ws-text (or web-speech-text "")
        wh-text (or whisper-text "")
        ws-bigrams (bigram-set ws-text)
        wh-bigrams (bigram-set wh-text)
        intersection-size (count (cset/intersection ws-bigrams wh-bigrams))
        union-denominator (+ (count ws-bigrams) (count wh-bigrams))
        similarity (if (zero? union-denominator)
                     1.0
                     (double (/ (* 2 intersection-size) union-denominator)))]
    {:similarity similarity
     :web-speech-text ws-text
     :whisper-text wh-text
     :word-count-diff (- (word-count ws-text) (word-count wh-text))}))

;; Malli function schemas register the spec for runtime validation and CLI discovery.
;; See: https://github.com/metosin/malli#function-schemas
(m/=> compare-transcripts
      [:=> [:cat [:maybe :string] [:maybe :string]] schemas/TranscriptComparison])

(defn merge-transcripts
  "Merges two transcripts using a simple heuristic strategy:
   - If only one is present, use it
   - If both are present and similar (>0.8), prefer Whisper (higher quality)
   - If both are present and different, prefer the longer one
   Returns the merged text string."
  [web-speech-text whisper-text]
  (cond
    (and (str/blank? web-speech-text) (str/blank? whisper-text))
    ""

    (str/blank? whisper-text)
    (str/trim web-speech-text)

    (str/blank? web-speech-text)
    (str/trim whisper-text)

    :else
    (let [comparison (compare-transcripts web-speech-text whisper-text)]
      (if (> (:similarity comparison) 0.8)
        ;; High similarity — prefer Whisper (generally more accurate)
        (str/trim whisper-text)
        ;; Low similarity — prefer the longer text (more content captured)
        (if (>= (word-count web-speech-text) (word-count whisper-text))
          (str/trim web-speech-text)
          (str/trim whisper-text))))))

(m/=> merge-transcripts [:=> [:cat [:maybe :string] [:maybe :string]] :string])

(defn format-transcript
  "Normalizes a transcript: trims whitespace, collapses multiple spaces,
   and optionally capitalizes the first letter."
  [text]
  (if (str/blank? text)
    ""
    (let [trimmed (str/trim text)
          collapsed (str/replace trimmed #"\s+" " ")]
      (str (str/upper-case (subs collapsed 0 1))
           (subs collapsed 1)))))

(m/=> format-transcript [:=> [:cat :string] :string])

(defn build-transcript-message
  "Builds a TranscriptMessage map from raw inputs.
   Merges the two transcript sources and assigns an ID and timestamp."
  [{:keys [id audio-id web-speech-text whisper-text created-at]}]
  (let [merged (merge-transcripts web-speech-text whisper-text)]
    {:id id
     :audio-id audio-id
     :web-speech-text web-speech-text
     :whisper-text whisper-text
     :merged-text (format-transcript merged)
     :created-at created-at}))

(m/=> build-transcript-message
      [:=> [:cat [:map
                  [:id common/Id]
                  [:audio-id common/Id]
                  [:web-speech-text {:optional true} [:maybe :string]]
                  [:whisper-text {:optional true} [:maybe :string]]
                  [:created-at common/Timestamp]]]
       schemas/TranscriptMessage])

;; ---- REPL Examples ----
(comment
  ;; Compare two similar transcripts
  (compare-transcripts "hello world how are you" "hello world how are you doing")
  ;; => {:similarity 0.85..., :word-count-diff -1, ...}

  ;; Merge transcripts — picks Whisper when similar
  (merge-transcripts "hello world" "Hello world.")
  ;; => "Hello world."

  ;; Build a full transcript message
  (build-transcript-message
    {:id "msg-1"
     :audio-id "audio-1"
     :web-speech-text "hello world"
     :whisper-text "Hello, world."
     :created-at 1710000000000})
  ;; => {:id "msg-1", :merged-text "Hello, world.", ...}
  )

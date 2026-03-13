(ns voice.core.schemas
  "Domain schemas for the Core module.
   These define the shape of data flowing through pure functions.

   Two domains live here:
   1. User — the original template domain (kept for reference)
   2. Transcription — voice recording and transcript entities"
  (:require [voice.schemas.common :as common]))

;; --- User domain schemas (template original) ---

(def UserName
  "A valid user name."
  [:string {:min 1 :max 100}])

(def User
  "A complete user entity."
  [:map
   [:id common/Id]
   [:name UserName]
   [:email common/Email]
   [:created-at common/Timestamp]])

(def UserInput
  "Raw user input before validation."
  [:map
   [:name :string]
   [:email :string]])

;; --- Transcription domain schemas ---

(def TranscriptSource
  "Where a transcript came from.
   See: https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition"
  [:enum :web-speech :whisper :merged])

(def Transcript
  "A single transcription result from one source."
  [:map
   [:id common/Id]
   [:text :string]
   [:source TranscriptSource]
   [:confidence {:optional true} [:maybe [:double {:min 0.0 :max 1.0}]]]
   [:created-at common/Timestamp]])

(def AudioChunk
  "Metadata about a recorded audio segment.
   The actual binary data lives outside the pure Core layer."
  [:map
   [:id common/Id]
   [:duration-ms common/PosInt]
   [:format [:enum :webm :wav :mp3]]
   [:sample-rate common/PosInt]
   [:created-at common/Timestamp]])

(def TranscriptMessage
  "A complete message combining transcripts from multiple sources.
   This is the main entity that flows from phone → server → dashboard."
  [:map
   [:id common/Id]
   [:audio-id common/Id]
   [:web-speech-text {:optional true} [:maybe :string]]
   [:whisper-text {:optional true} [:maybe :string]]
   [:merged-text :string]
   [:created-at common/Timestamp]])

(def TranscriptComparison
  "Result of comparing two transcript texts."
  [:map
   [:similarity :double]
   [:web-speech-text :string]
   [:whisper-text :string]
   [:word-count-diff :int]])

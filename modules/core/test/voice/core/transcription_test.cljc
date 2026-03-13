(ns voice.core.transcription-test
  (:require #?(:clj  [clojure.test :refer [deftest is testing]]
               :cljs [cljs.test :refer-macros [deftest is testing]])
            [voice.core.transcription :as tx]
            [clojure.string :as str]))

(deftest compare-transcripts-test
  (testing "identical texts have similarity 1.0"
    (let [result (tx/compare-transcripts "hello world" "hello world")]
      (is (= 1.0 (:similarity result)))
      (is (= 0 (:word-count-diff result)))))

  (testing "completely different texts have low similarity"
    (let [result (tx/compare-transcripts "hello world" "xyz abc")]
      (is (< (:similarity result) 0.3))))

  (testing "nil/blank inputs handled gracefully"
    (let [result (tx/compare-transcripts nil nil)]
      (is (= 1.0 (:similarity result))))
    (let [result (tx/compare-transcripts "hello" nil)]
      (is (= 0.0 (:similarity result))))
    (let [result (tx/compare-transcripts nil "hello")]
      (is (= 0.0 (:similarity result)))))

  (testing "word-count-diff reflects difference"
    (let [result (tx/compare-transcripts "one two three" "one two")]
      (is (= 1 (:word-count-diff result))))))

(deftest merge-transcripts-test
  (testing "both blank returns empty string"
    (is (= "" (tx/merge-transcripts "" "")))
    (is (= "" (tx/merge-transcripts nil nil))))

  (testing "one blank returns the other"
    (is (= "hello world" (tx/merge-transcripts "hello world" nil)))
    (is (= "hello world" (tx/merge-transcripts nil "hello world")))
    (is (= "hello world" (tx/merge-transcripts "hello world" ""))))

  (testing "similar texts prefer whisper"
    ;; When texts are very similar (>0.8 Dice), we prefer Whisper
    (is (= "Hello, world."
           (tx/merge-transcripts "hello world" "Hello, world."))))

  (testing "very different texts prefer longer"
    ;; When texts differ significantly, pick the one with more words
    (is (= "this is a much longer transcript with more content"
           (tx/merge-transcripts
             "this is a much longer transcript with more content"
             "short")))))

(deftest format-transcript-test
  (testing "trims and capitalizes"
    (is (= "Hello world" (tx/format-transcript "  hello world  "))))

  (testing "collapses multiple spaces"
    (is (= "Hello world foo" (tx/format-transcript "hello   world   foo"))))

  (testing "blank returns empty string"
    (is (= "" (tx/format-transcript "")))
    (is (= "" (tx/format-transcript "   ")))))

(deftest build-transcript-message-test
  (testing "builds complete message with merged text"
    (let [result (tx/build-transcript-message
                   {:id "msg-1"
                    :audio-id "audio-1"
                    :web-speech-text "hello world"
                    :whisper-text "Hello, world."
                    :created-at 1710000000000})]
      (is (= "msg-1" (:id result)))
      (is (= "audio-1" (:audio-id result)))
      (is (string? (:merged-text result)))
      (is (not (str/blank? (:merged-text result))))))

  (testing "handles missing whisper text"
    (let [result (tx/build-transcript-message
                   {:id "msg-2"
                    :audio-id "audio-2"
                    :web-speech-text "just web speech"
                    :whisper-text nil
                    :created-at 1710000000000})]
      (is (= "Just web speech" (:merged-text result))))))

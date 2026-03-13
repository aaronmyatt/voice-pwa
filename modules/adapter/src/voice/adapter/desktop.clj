(ns voice.adapter.desktop
  "JVM adapter for macOS desktop integration: notifications, clipboard, and
   typing text at the current cursor position.

   Uses osascript (AppleScript) for all three — no external dependencies.
   These only work on macOS. The functions are no-ops on other platforms.

   Note: 'Type at cursor' requires the app to have Accessibility permissions.
   System Preferences → Privacy & Security → Accessibility → enable your terminal.
   See: https://support.apple.com/guide/mac-help/allow-accessibility-apps-to-access-your-mac-mh43185/mac"
  (:require [malli.core :as m]
            [clojure.java.shell :refer [sh]]
            [clojure.string :as str]))

(defn- mac?
  "Returns true if running on macOS."
  []
  (str/starts-with? (System/getProperty "os.name" "") "Mac"))

(defn notify!
  "Shows a macOS system notification with the given title and message.
   See: https://developer.apple.com/library/archive/documentation/AppleScript/Conceptual/AppleScriptLangGuide/"
  [title message]
  (when (mac?)
    (sh "osascript" "-e"
        (str "display notification \"" (str/replace message "\"" "\\\"")
             "\" with title \"" (str/replace title "\"" "\\\"") "\"")))
  nil)

(m/=> notify! [:=> [:cat :string :string] :any])

(defn copy-to-clipboard!
  "Copies text to the macOS system clipboard via pbcopy.
   See: https://ss64.com/mac/pbcopy.html"
  [text]
  (when (mac?)
    (let [proc (.exec (Runtime/getRuntime) (into-array String ["pbcopy"]))
          os (.getOutputStream proc)]
      (.write os (.getBytes text "UTF-8"))
      (.close os)
      (.waitFor proc)))
  nil)

(m/=> copy-to-clipboard! [:=> [:cat :string] :any])

(defn type-at-cursor!
  "Types text at the current cursor position using AppleScript keystroke events.
   This simulates actual keystrokes, so it works in any focused text field.

   Requires Accessibility permissions for the terminal/app running the JVM.
   Falls back to clipboard paste (Cmd+V) for reliability with special characters.

   See: https://developer.apple.com/library/archive/documentation/AppleScript/Conceptual/AppleScriptLangGuide/"
  [text]
  (when (and (mac?) (seq text))
    ;; Strategy: set clipboard → Cmd+V paste → restore old clipboard.
    ;; This is more reliable than `keystroke` for Unicode, newlines, punctuation.
    (let [;; Save current clipboard
          old-clipboard (:out (sh "pbpaste"))
          ;; Set new text to clipboard
          _ (copy-to-clipboard! text)
          ;; Small delay to ensure clipboard is set
          _ (Thread/sleep 50)
          ;; Simulate Cmd+V paste
          result (sh "osascript" "-e"
                     "tell application \"System Events\" to keystroke \"v\" using command down")]
      ;; Restore old clipboard after a short delay
      (future
        (Thread/sleep 500)
        (copy-to-clipboard! old-clipboard))
      result))
  nil)

(m/=> type-at-cursor! [:=> [:cat :string] :any])

;; ---- REPL Examples ----
(comment
  ;; Show a notification
  (notify! "Voice Relay" "New transcript arrived!")

  ;; Copy to clipboard
  (copy-to-clipboard! "Hello from Voice Relay")

  ;; Type at cursor (focus a text field first!)
  (type-at-cursor! "Hello from Voice Relay")
  )

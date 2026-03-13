(ns user
  "REPL entry point. Loads all modules for interactive development.

   Start a REPL with: bb nrepl
   Then this namespace is loaded automatically."
  (:require [voice.core.user :as user]
            [voice.core.schemas :as core-schemas]
            [voice.adapter.user-store :as store]
            [voice.app.main :as app]
            [voice.schemas.common :as common]
            [malli.core :as m]
            [malli.dev :as dev]))

(defn start!
  "Initialize development environment.
   Call this after starting the REPL to enable Malli instrumentation."
  []
  (dev/start!)
  (println "FCIS dev environment started.")
  (println "Malli instrumentation enabled — schema violations will throw.")
  (println)
  (println "Available namespaces:")
  (println "  user/...         — this namespace (REPL helpers)")
  (println "  voice.core.user   — pure user functions")
  (println "  voice.adapter.user-store — user persistence")
  (println "  voice.app.main    — application wiring")
  :ready)

;; ---- REPL Examples ----
(comment
  ;; Start dev environment
  (start!)

  ;; Try core functions
  (user/validate-email "alice@example.com")
  ;; => {:valid? true, :reason nil}

  (user/create-user "Alice" "alice@example.com")
  ;; => {:id "..." :name "Alice" :email "alice@example.com" :created-at ...}

  ;; Try adapter functions
  (store/save-user! "/tmp/voice-dev" (user/create-user "Bob" "bob@example.com"))

  (store/list-users "/tmp/voice-dev")

  ;; Try app functions
  (app/register-user! {:store-dir "/tmp/voice-dev"
                        :name "Charlie"
                        :email "charlie@example.com"})
  )

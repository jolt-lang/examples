(ns app.core
  "A standard TodoMVC built with glimmer — a dynamic list of todos you can add,
  check off, delete, filter, and bulk-clear, all reactive.

  State model — one reactive atom holds the board for a mounted tree, with
  focused views derived from it. The reactive graph is code, not state: the
  Form-2 root todo-app builds a fresh board on every mount, and mirrors its
  value into `board`, the one defonce atom that outlives a reload. Under
  `jolt watch` a saved file reloads the namespaces and calls after-ns-reload,
  which re-mounts todo-app in the same window: glimmer tears down the old tree,
  the new code builds its cells around the current board value, and your todos
  carry over.
    - board    : defonce plain atom holding the board data across reloads
    - atom     : reactive source of truth for the mounted tree (in make-board)
    - cursors  : writable lenses over [:draft], [:filter], [:sort-done-last]
    - reactions: read-only derived cells — remaining, done count, visible todos

  Components — Form-1 leaves live in app.widgets; the Form-2 root render lives
  here and reads the reactive cells make-board created. Events — :on-change /
  :on-activate (entry), :on-click (buttons), :on-toggled (checkbutton) all appear.

  Rows are keyed by todo :id and interactive: each carries its own toggle and
  delete handlers, bound to that id. glimmer's keyed reconciler matches rows by
  :key, so a row's widgets and once-wired signals follow its todo across
  add/remove/reorder/filter instead of capturing a stale position — that is what
  lets the list grow, shrink, and reorder safely while you interact with it."
  (:refer-clojure :exclude [atom])
  (:require [clojure.string :as str]
            [glimmer.ratom :as r :refer [atom cursor reaction]]
            [glimmer.core :as ui]
            [glimmer-gtk.core]                  ; installs the GTK4 backend
            [app.widgets :as w]))

(defn- title []
  [:label {:markup [:span {:size "30000" :weight "bold" :foreground "#b83f45"} "todos"]
           :halign :center :margin-top 16 :margin-bottom 8}])

;; Toggle-all chevron + the add entry, on one row. The chevron flips every todo
;; between done and active; the entry adds on Enter (or the add button).
(defn- add-bar [total all-done? toggle-all draft-cursor on-add]
  [:hbox {:spacing 8 :valign :center :margin-start 14 :margin-end 14 :margin-bottom 6}
   [:button {:label     "⌄"
             :on-click  toggle-all
             :sensitive (pos? total)
             :tooltip   (if all-done? "mark all active" "mark all complete")
             :valign    :center}]
   [w/command-bar draft-cursor on-add]])

(defn- empty-state [total filter-val]
  [:label {:markup [:span {:foreground "#8e939d"}
                    (if (zero? total)
                      "No todos yet — add one above to get started."
                      (str "No " (name filter-val) " todos — try another filter."))]
           :halign :center :margin 24}])

(defn- todo-list [visible total filter-val toggle-todo delete-todo]
  [:scrolled {:vexpand true
              :margin-start 14 :margin-end 14}
   [:vbox {:spacing 4 :margin 4}
    (if (seq visible)
      (for [{:keys [id text done]} visible]
        ;; {:key id} matches this row to its todo by identity; the leading map is
        ;; stripped before task-row is called. Handlers close over id, not index.
        [w/task-row {:key id} text done
         (fn [] (toggle-todo id))
         (fn [] (delete-todo id))])
      [empty-state total filter-val])]])

(defn- count-markup [remaining]
  [:span [:b remaining] (str " item" (when (not= remaining 1) "s") " left")])

;; The footer: items-left count, the three filters, a done-last sort toggle, and
;; clear-completed. Two compact rows so nothing is cramped.
(defn- footer [remaining done-count filter-cursor sort-cursor clear-completed]
  [:vbox {:spacing 8 :margin-start 14 :margin-end 14 :margin-top 4 :margin-bottom 14}
   [:hbox {:spacing 10 :valign :center}
    [:label {:markup (count-markup remaining) :hexpand true :halign :start :xalign 0.0}]
    [:checkbutton {:label      "done last"
                   :active     @sort-cursor
                   :on-toggled (fn [] (swap! sort-cursor not))
                   :tooltip    "sort completed todos to the bottom"}]]
   [:hbox {:spacing 8 :valign :center}
    [w/filter-bar filter-cursor]
    [:button {:label     "clear completed"
              :on-click  clear-completed
              :sensitive (pos? done-count)
              :tooltip   "remove completed todos"}]]])

(def initial-board
  {:tasks   [{:id 1 :text "Read the glimmer README"  :done true}
             {:id 2 :text "Build the showcase app"   :done false}
             {:id 3 :text "Wire a signal to an atom" :done false}
             {:id 4 :text "Ship something with it"   :done false}]
   :filter  :all
   :sort-done-last false
   :draft   ""
   :next-id 5})

;; The board data outlives a reload. It is a plain atom, not a reactive cell:
;; the cells are code, rebuilt from this value each time todo-app mounts (see
;; make-board). jolt watch reloads the namespaces and calls after-ns-reload,
;; which re-mounts todo-app in the same window; the new tree starts from the
;; current todos. Plain defs (initial-board, widgets, cells) are re-evaluated.
(defonce board (clojure.core/atom initial-board))

;; Build one generation of the reactive board around the value in `board`: the
;; root atom, its cursors and reactions, and the mutations that close over them.
;; Every write to the root atom — cursor writes included — mirrors back into
;; `board`, so the next mount starts with the current todos. When glimmer
;; unmounts the old tree, its subscriptions detach and the old generation is
;; left to be collected; no watcher outlives it on the persistent atom.
(defn- make-board []
  (let [state (atom @board)
        _     (r/-add-watch! state
                             (fn [_] (clojure.core/reset! board @state)))

        ;; cursors: writable lenses over the root atom
        draft (cursor state [:draft])
        flt   (cursor state [:filter])
        sort? (cursor state [:sort-done-last])

        ;; reactions: read-only derived cells
        remaining  (reaction (count (remove :done (:tasks @state))))
        done-count (reaction (count (filter :done (:tasks @state))))
        visible    (reaction
                     (let [ts     (:tasks @state)
                           picked (case @flt
                                    :active (remove :done ts)
                                    :done   (filter :done ts)
                                    ts)]
                       (if @sort?
                         (sort-by (fn [t] [(if (:done t) 1 0) (:id t)]) picked)
                         picked)))

        ;; mutations: plain fns over the root atom
        add-todo (fn []
                   (let [text (str/trim @draft)]
                     (when (seq text)
                       (swap! state (fn [s]
                                      (-> s
                                          (update :tasks conj {:id (:next-id s) :text text :done false})
                                          (assoc :draft "")
                                          (update :next-id inc)))))))
        toggle-todo  (fn [id]
                       (swap! state update :tasks
                              (fn [ts] (mapv (fn [t] (if (= (:id t) id) (update t :done not) t)) ts))))
        delete-todo  (fn [id]
                       (swap! state update :tasks
                              (fn [ts] (vec (remove (fn [t] (= (:id t) id)) ts)))))
        toggle-all   (fn []
                       (swap! state update :tasks
                              (fn [ts] (let [target (not (every? :done ts))]
                                         (mapv (fn [t] (assoc t :done target)) ts)))))
        clear-completed (fn [] (swap! state update :tasks #(vec (remove :done %))))]
    {:state state
     :draft draft :flt flt :sort? sort?
     :remaining remaining :done-count done-count :visible visible
     :add-todo add-todo :toggle-todo toggle-todo :delete-todo delete-todo
     :toggle-all toggle-all :clear-completed clear-completed}))

;; The root component is Form-2: the outer fn runs once on mount (and once again
;; on every reload!, which unmounts the old tree and mounts a fresh todo-app),
;; building this tree's reactive board; the inner render fn derefs its cells, so
;; it re-renders when any changes and picks up redefined child widgets.
(defn todo-app []
  (let [{:keys [draft flt sort? remaining done-count visible
                add-todo toggle-todo delete-todo toggle-all clear-completed]}
        (make-board)]
    (fn []
      (let [total     (+ @remaining @done-count)
            all-done? (and (pos? total) (zero? @remaining))]
        [:vbox {:spacing 0}
         [title]
         [add-bar total all-done? toggle-all draft add-todo]
         [:separator]
         [todo-list @visible total @flt toggle-todo delete-todo]
         [:separator]
         [footer @remaining @done-count flt sort? clear-completed]]))))

;; Set while the window is open so a reload that lands before -main or after the
;; window closes doesn't print "no running app to reload".
(defonce running? (clojure.core/atom false))

(defn after-ns-reload
  "jolt watch calls this after this namespace loads back on top of itself. This
  namespace requires every component, so editing app.widgets (or anything else
  it requires) reloads app.core too, last. Re-mount the root in the open window
  so the new code replaces the rendered tree; `board` carries the state over."
  []
  (when @running?
    (ui/reload! todo-app)))

(defn -main [& _]
  (clojure.core/reset! running? true)
  (try
    (ui/run todo-app
            :title "glimmer · todos"
            :width 460 :height 600
            :app-id "glimmer.app.todos")
    (finally
      (clojure.core/reset! running? false))))

;; Live development, both in one window:
;;   jolt watch -m app.core    (or: jolt dev) opens the window and reloads on
;;                             save: jolt reloads changed namespaces and
;;                             after-ns-reload re-mounts the tree in place.
;;   jolt nrepl-server         connect your editor, evaluate (-main) to open the
;;                             window, then after redefining components call
;;                             (ui/reload! todo-app) to swap in the new code.
;; Either way `board` keeps your current todos across the rebuild; reset them
;; explicitly with (clojure.core/reset! board initial-board) when you want a
;; clean slate.
(comment
  (-main)
  (ui/reload! todo-app))
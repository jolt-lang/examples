(ns markdown-gui.test-backend
  "An in-memory glimmer backend for tests: a widget is an atom
  `{:id :tag :props :children}`, so a test can read what was drawn and call a
  widget's handlers as the toolkit would."
  (:require [glimmer.backend :as b]
            [glimmer.core :as ui]))

(defonce ^:private ids (atom 0))

(def ^:private backend
  {:name :test
   :create! (fn [tag props] (atom {:id (swap! ids inc) :tag tag :props props :children []}))
   :apply-props! (fn [_ w props] (swap! w update :props merge props))
   :append-child! (fn [_ p c] (swap! p update :children conj c))
   :remove-child! (fn [_ p c] (swap! p update :children (fn [cs] (vec (remove #(identical? % c) cs)))))
   :replace-child! (fn [_ p o n] (swap! p update :children (fn [cs] (mapv #(if (identical? % o) n %) cs))))
   :reorder-child! (fn [_ p c sib]
                     (swap! p update :children
                            (fn [cs] (let [without (vec (remove #(identical? % c) cs))
                                           i (if sib (inc (.indexOf without sib)) 0)]
                                       (vec (concat (subvec without 0 i) [c] (subvec without i)))))))})

(defn mount
  "Install the backend and mount `hiccup` into a fresh root; returns the root."
  [hiccup]
  (b/register! backend)
  (let [root (atom {:id 0 :tag :root :props {} :children []})]
    (ui/mount root :root hiccup)
    root))

(defn find-by
  "The first widget under `w` whose props match `pred`."
  [w pred]
  (if (pred (:props @w))
    w
    (some #(find-by % pred) (:children @w))))

(defn by-id [w id] (find-by w #(= id (:id %))))

(defn labels
  "The text of every plain label under `w`, in order."
  [w]
  (if (= :label (:tag @w))
    (concat [(:label (:props @w))] (mapcat labels (:children @w)))
    (mapcat labels (:children @w))))

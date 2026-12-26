(ns markdown-gui.render
  "A markdown document as a page for the datastar client: glimmer hiccup with
  Datastar's attributes, which the client draws with whatever backend it runs.

  The document is read by jotdown with the widgets of `catalog`: a form is
  written as tags, and its fields are the signals it sends back. Every element
  has an id, made from what it says, so a page sent again keeps the elements
  that did not change and the client patches the rest in place.

  How text looks is the backend's, since the server draws for one client at a
  time: the client says which backend it runs and the page is laid out in its
  units and its way of styling text (see `backends`). `:generic` is plain labels
  and no styling, for a backend that is none of them.

      (render \"# Hi\\n\\nHello.\\n\" {:backend :gtk})
      (analyze markdown {:backend :tui})   ; {:page … :title … :warnings […]}"
  (:require [clojure.string :as str]
            [clojure.walk :as walk]
            [jotdown.core :as jd]
            [markdown-gui.expr :as expr]))

(def catalog
  "The widgets a document may name, as jotdown's component catalog: blocks,
  inline components, and coloured words."
  {:blocks #{"form" "input" "textarea" "checkbox" "switch" "radio-group" "radio"
             "select" "option" "slider" "button" "row" "column" "card" "divider"
             "state" "let" "metric"}
   :inlines #{"badge" "word"}
   :colors true})

(defn parse
  "`markdown` read with the widgets of `catalog`. Any text is a document."
  [markdown]
  (jd/parse-widgets (str markdown) catalog))

(def submit-url
  "Where a form's submit button posts, unless the form says otherwise."
  "/submit")

;; ---- text -----------------------------------------------------------------------

(def palette
  "The colours a coloured word may name (`[word]{.blue}`), as a backend that
  knows colours draws them."
  {"red" "#dc2626" "orange" "#ea580c" "yellow" "#ca8a04" "green" "#16a34a"
   "teal" "#0d9488" "blue" "#2563eb" "purple" "#9333ea" "pink" "#db2777"
   "gray" "#6b7280"})

(def ^:private heading-sizes
  {1 "xx-large" 2 "x-large" 3 "large" 4 "medium" 5 "medium" 6 "medium"})

(defn- wrap-line
  "`line` wrapped to `width` cells, on its spaces."
  [line width]
  (loop [out "" [w & ws] (remove str/blank? (str/split line #"\s+"))]
    (cond
      (nil? w) out
      (empty? out) (recur w ws)
      :else (let [longer (str out " " w)]
              (if (> (count longer) width)
                (str out "\n" (wrap-line (str/join " " (cons w ws)) width))
                (recur longer ws))))))

(defn- wrap-text
  [s width]
  (str/join "\n" (map #(wrap-line % width) (str/split s #"\n"))))

(defn- plain-run
  "A run as text with no styling; a link keeps its address when it is not what
  the link says."
  [{:keys [text style]}]
  (let [href (:href style)]
    (str text (when (and href (not= href text)) (str " (" href ")")))))

;; ---- backends -----------------------------------------------------------------------
;;
;; How each backend draws and lays out a page. `:text` draws a paragraph's runs
;; and `:heading` a heading's (its level, the runs), `:code` a block of code;
;; `:units` are the gaps of a page (`:page` around it, `:block` between blocks,
;; `:inline` between things side by side) and `:task` how a task list marks an
;; item. A run is `{:text … :style {:bold :italic :code :strike :color :href}}`.

(defn- pango-run
  "A run as Pango markup for a GTK label: one span carries the whole style."
  [{:keys [text style]}]
  (let [attrs (cond-> (when (:code style) {:font_family "monospace"})
                (:bold style) (assoc :weight "bold")
                (:italic style) (assoc :style "italic")
                (:strike style) (assoc :strikethrough true)
                (:color style) (assoc :foreground (palette (:color style))))
        inner (if (seq attrs) [:span attrs text] text)]
    (if (:href style) [:a {:href (:href style)} inner] inner)))

(defn- backends
  "`width` is the cells a terminal has to draw on.

  Pango markup is one element: the client reads a vector that starts with a
  string as an element, so a bare run at the top would be read as one."
  [width]
  (letfn [(gtk-label [markup id] {:id id :markup markup :wrap true :xalign 0.0})
          (tui-label [text bold id] (cond-> {:id id :label (wrap-text text width)} bold (assoc :bold true)))
          (plain-label [text id] {:id id :label text})
          (gtk-heading [level runs id]
            [:label (gtk-label (into [:span {:weight "bold" :size (heading-sizes level)}] (map pango-run runs)) id)])]
    {:gtk
     {:text (fn [runs id] [:label (gtk-label (into [:span] (map pango-run runs)) id)])
      :heading gtk-heading
      :code (fn [code id] [:label {:id id :markup [:span {:font_family "monospace"} code] :xalign 0.0}])
      :units {:page 16 :block 10 :inline 6}
      :task {:done "☑" :todo "☐"}}
     :tui
     {:text (fn [runs id]
              [:label (tui-label (str/join (map (fn [{:keys [text style]}]
                                                  (if (:code style) (str "`" text "`") (plain-run {:text text :style style})))
                                                runs))
                                    (and (seq runs) (every? #(-> % :style :bold) runs))
                                    id)])
      :heading (fn [_ runs id] [:label (tui-label (str/join (map plain-run runs)) true id)])
      :code (fn [code id] [:label (plain-label code id)])
      :units {:page 1 :block 1 :inline 1}
      :task {:done "[x]" :todo "[ ]"}}
     :generic
     {:text (fn [runs id] [:label (plain-label (str/join (map plain-run runs)) id)])
      :heading (fn [_ runs id] [:label (plain-label (str/join (map plain-run runs)) id)])
      :code (fn [code id] [:label (plain-label code id)])
      :units {:page 4 :block 4 :inline 2}
      :task {:done "x" :todo "o"}}}))

(defn backend?
  "Whether a client may say it draws with `backend`."
  [backend]
  (contains? (backends 0) backend))

;; ---- a render's context ----------------------------------------------------------------

(defn- next-id
  "`base` the first time it is asked for, `base-2` the second and so on: an id
  has to be unique in a page."
  [ctx base]
  (let [n (get @(:ids ctx) base 0)]
    (swap! (:ids ctx) assoc base (inc n))
    (if (zero? n) base (str base "-" (inc n)))))

(defn- warn
  "Note what a document asked for that the page could not do; returns nil, so a
  branch that only warns draws nothing."
  [ctx message]
  (vswap! (:warnings ctx) conj message)
  nil)

(defn- context [backend opts]
  {:backend backend
   :ids (atom {})
   :warnings (volatile! [])
   :status (:status opts)})

(defn- units [ctx] (:units (:backend ctx)))

;; ---- reading a node ---------------------------------------------------------------------

(defn- plain
  "What `node` says with no formatting."
  [node]
  (jd/node->text node))

(defn- attr
  "How a component wrote its attribute `k` (`nil` without it): `[:text …]`,
  `[:word …]`, `[:expr …]`, or `true` for a flag."
  [node k]
  (reduce (fn [_ [n v]]
            (when (= n k) (reduced (if (= :flag v) true v))))
          nil (jd/attributes node)))

(defn- as-number
  "A number as written: already one, or the text of one."
  [x]
  (cond
    (number? x) x
    (string? x) (or (parse-long x) (parse-double x))
    :else nil))

(defn- value
  "The value of a component's attribute `k`: a word is a number or a boolean
  when it reads as one, text and an expression are their text, a flag is true."
  [node k]
  (let [a (attr node k)]
    (case a
      true true
      nil nil
      (let [[kind v] a]
        (case kind
          :word (or (as-number v) ({"true" true "false" false "null" nil} v) v)
          v)))))

(defn- nvalue
  "The number a component wrote for attribute `k`, or `default`."
  [node k default]
  (or (as-number (value node k)) default))

(defn- component? [node name]
  (and (= :component (jd/kind node)) (= name (jd/name node))))

(defn- read-expr
  "The form for expression source `s`, total over signals not set yet (see
  `markdown-gui.expr/safe`), or nil, said as a warning under `what`."
  [ctx s what]
  (try (expr/safe (expr/parse s))
       (catch Exception e (warn ctx (str what ": " (ex-message e))) nil)))

(defn- deep-merge [a b]
  (if (and (map? a) (map? b)) (merge-with deep-merge a b) b))

;; A declaration is drawn by its container: `<state count={1} />` starts signals
;; on it, `<let total={count * step} />` adds computed ones.

(defn- declaration? [node]
  (and (= :component (jd/kind node)) (#{"state" "let"} (jd/name node))))

(defn- state-of
  "A `<state>` as the signals it starts: each attribute a value, or a warning."
  [ctx node]
  (into {} (keep (fn [[k v]]
                   (let [[kind text] (when (vector? v) v)
                         x (cond
                             (= :flag v) true
                             (= :text kind) text
                             :else (expr/literal text))]
                     (if (some? x)
                       [(keyword k) x]
                       (warn ctx (str "<state> " k " is not a value: " (pr-str text))))))
                 (jd/attributes node))))

(defn- let-of
  "A `<let>` as computed signals: each attribute an expression."
  [ctx node]
  (into {} (keep (fn [[k v]]
                   (when-let [e (read-expr ctx (nth v 1) (str "<let> " k))]
                     [(keyword k) (expr/source e)]))
                 (jd/attributes node))))

(defn- with-declarations
  "`props` carrying the declarations among `nodes`."
  [ctx props nodes]
  (let [declared (filter declaration? nodes)
        signals (reduce deep-merge {} (map (partial state-of ctx) (filter #(component? % "state") declared)))
        computed (into {} (mapcat (partial let-of ctx) (filter #(component? % "let") declared)))]
    (cond-> props
      (seq signals) (assoc :data-signals-if-missing signals)
      (seq computed) (assoc :data-computed computed))))

(defn- undeclared
  "The nodes a container draws: everything but its declarations."
  [nodes]
  (remove declaration? nodes))

(def ^:private inline-kinds
  "The nodes that stand inside a line of text."
  #{:text :soft-break :hard-break :emphasis :strong :strike :code :link :image
    :html :math :footnote-ref :value :color})

(defn- says-one-line?
  "Whether what `node` holds is the text of one line rather than blocks, as a
  component written on one line holds (`<card>Total: {total}</card>`)."
  [node]
  (boolean (some-> (jd/first-child node) jd/kind inline-kinds)))

;; ---- inline content -----------------------------------------------------------------------

(declare inline-runs-of)

(defn- inline-runs
  "The inline children of `node` as runs, styled over `style`."
  [ctx node style]
  (mapcat (fn [child] (inline-runs-of ctx child style)) (jd/children node)))

(defn- inline-runs-of
  "The runs of one inline `node`."
  [ctx node style]
  (case (jd/kind node)
    :text [{:text (jd/text node) :style style}]
    :soft-break [{:text " " :style style}]
    :hard-break [{:text "\n" :style style}]
    :strong (inline-runs ctx node (assoc style :bold true))
    :emphasis (inline-runs ctx node (assoc style :italic true))
    :strike (inline-runs ctx node (assoc style :strike true))
    :code [{:text (jd/text node) :style (assoc style :code true)}]
    :link (inline-runs ctx node (assoc style :href (jd/dest node)))
    :image [{:text (let [alt (plain node) src (jd/dest node)]
                     (str "[image: " (if (or (str/blank? alt) (= alt src)) src (str alt " " src)) "]"))
             :style style}]
    :html [{:text (jd/text node) :style style}]
    :math [{:text (str "$" (jd/text node) "$") :style (assoc style :code true)}]
    :footnote-ref [{:text (str "[" (jd/start node) "]") :style style}]
    :color (inline-runs ctx node (cond-> style
                                   (not (str/blank? (jd/name node))) (assoc :color (jd/name node))))
    :value (if-let [e (read-expr ctx (jd/text node) "a value")]
             [{:text (jd/text node) :expr e}]
             [{:text (str "{" (jd/text node) "}") :style style}])
    :component (if (= "badge" (jd/name node))
                 (inline-runs ctx node (assoc style :bold true :color (value node "color")))
                 (inline-runs ctx node style))
    (inline-runs ctx node style)))

(defn- merge-runs
  "Runs side by side with the same style read as one."
  [runs]
  (reduce (fn [out r]
            (if (empty? (:text r))
              out
              (if-let [l (peek out)]
                (if (and (nil? (:expr l)) (nil? (:expr r)) (= (:style l) (:style r)))
                  (conj (pop out) (assoc l :text (str (:text l) (:text r))))
                  (conj out r))
                (conj out r))))
          [] runs))

(defn- inline-el
  "The element for a node's inline content, or nil when it says nothing. A
  value (`{total}`) is a label of its own beside the text, drawn from its
  signal."
  [ctx node prefix style]
  (let [runs (merge-runs (inline-runs ctx node style))
        id (next-id ctx (str prefix "-" (expr/slug (plain node))))
        b (:backend ctx)]
    (when (seq runs)
      (if (some :expr runs)
        (into [:hbox {:id id :spacing 0}]
              (mapcat (fn [group]
                        (if (:expr (first group))
                          (for [{:keys [expr]} group]
                            [:label {:id (next-id ctx (str id "-v")) :data-text (expr/source (list 'str expr))}])
                          [((:text b) group (next-id ctx (str id "-s")))]))
                      (partition-by (comp some? :expr) runs)))
        ((:text b) runs id)))))

;; ---- blocks -------------------------------------------------------------------------------

(declare render-nodes)

(defn- heading-el [ctx node]
  (let [runs (merge-runs (inline-runs ctx node {}))]
    ((:heading (:backend ctx)) (jd/heading-level node) runs
     (next-id ctx (str "h-" (expr/slug (plain node)))))))

(defn- code-el
  [ctx node]
  (let [code (str/trimr (jd/text node))
        word (or (not-empty (first (str/split (or (jd/info node) "") #"\s+")))
                 (first (str/split code #"\n")))
        id (next-id ctx (str "code-" (expr/slug (or word "code"))))]
    [:frame (cond-> {:id id} word (assoc :label word))
     ((:code (:backend ctx)) code (str id "-text"))]))

(defn- math-el [ctx node]
  (let [id (next-id ctx "math")]
    [:frame {:id id :label "math"} ((:code (:backend ctx)) (str/trimr (jd/text node)) (str id "-text"))]))

(defn- titled-frame
  "A frame named `label` around `nodes`."
  [ctx id label nodes]
  [:frame (cond-> {:id id} label (assoc :label label))
   (into [:vbox (with-declarations ctx {:id (str id "-body") :spacing (:block (units ctx))} nodes)]
         (render-nodes ctx (undeclared nodes)))])

(defn- content-of
  "What a container holding `node`'s children draws. One line of text (a
  component written on one line) is a paragraph of its own."
  [ctx node]
  (if (says-one-line? node)
    (when-let [p (inline-el ctx node "p" {})] [p])
    (render-nodes ctx (undeclared (jd/children node)))))

(defn- form-el
  "A quote, a callout, or one of the forms of a reply (`> [!NOTE] …`): a frame,
  titled as the form is named."
  [ctx node]
  (let [k (jd/kind node)
        title (jd/title node)
        said (case k
               :quote nil
               :tab title
               :callout (cond-> (str/upper-case (name (jd/callout node)))
                          (not (str/blank? title)) (str " · " title))
               (cond-> (str/upper-case (name k))
                 (not (str/blank? title)) (str " · " title)))
        named (case k :callout (name (jd/callout node)) :quote "quote" (name k))]
    (titled-frame ctx (next-id ctx (str named "-" (expr/slug (or title (plain node))))) said (jd/children node))))

(defn- item-el
  "A list item, or a footnote: its marker beside what it holds."
  [ctx node mark id]
  (into [:hbox {:id id :spacing (:inline (units ctx))}
         [:label {:id (str id "-mark") :label mark}]]
        [(into [:vbox {:id (str id "-body") :spacing 0}]
               (render-nodes ctx (jd/children node)))]))

(defn- list-el [ctx node]
  (let [ordered (jd/list-ordered? node)
        tight (jd/list-tight? node)
        start (jd/start node)
        task (:task (:backend ctx))]
    (into [:vbox {:id (next-id ctx "list") :spacing (if tight 0 (:block (units ctx)))}]
          (map-indexed (fn [i item]
                         (let [id (next-id ctx (str "li-" (expr/slug (plain item))))
                               mark (case (jd/item-task item)
                                      :done (:done task)
                                      :todo (:todo task)
                                      (if ordered (str (+ start i) ".") "•"))]
                           (item-el ctx item mark id)))
                       (jd/children node)))))

(defn- table-el [ctx node]
  (let [rows (jd/children node)
        cells (fn [row] (jd/children row))
        ncols (count (cells (first rows)))
        width-of (fn [c] (+ 2 (apply max (map (fn [row] (count (plain (nth (cells row) c)))) rows))))
        row-el (fn [row head?]
                 (into [:hbox {:id (next-id ctx (str "tr-" (if head? "head-" "") (expr/slug (str/join " " (map plain (cells row))))))
                               :spacing (:inline (units ctx))}]
                       (for [c (range ncols)
                              :let [cell (nth (cells row) c)
                                    el (inline-el ctx cell "td" {:bold head?})]]
                         (cond-> el
                           true (assoc-in [1 :width-request] (width-of c))
                           (= :right (jd/cell-align cell)) (assoc-in [1 :halign] :end)
                           (= :center (jd/cell-align cell)) (assoc-in [1 :halign] :center)))))]
    (into [:vbox {:id (next-id ctx "table") :spacing 0}]
          (concat [(row-el (first rows) (jd/row-head? (first rows)))]
                  (when (next rows)
                    (cons [:separator {:id (next-id ctx "table-rule")}]
                          (map #(row-el % false) (rest rows))))))))

;; ---- widgets -------------------------------------------------------------------------------
;;
;; A widget is a component (`<input … />`) drawn as glimmer elements with
;; Datastar's attributes: a field is bound to a signal (`:data-bind`), and the
;; form's submit button posts the signals of its fields to the server.

(def ^:private field-widgets
  "The widgets that hold a value the user sets, and so are bound to a signal."
  #{"input" "textarea" "checkbox" "switch" "radio-group" "select" "slider"})

(defn- stepper?
  "Whether `node` is a field whose value is a number in a range."
  [node]
  (or (component? node "slider") (= "number" (value node "type"))))

(defn- bind-path
  "The signal a field is bound to, as the client names it: a checkbox with a
  `value` is one option of the set its `bind` names (`langs.el`)."
  [node]
  (let [bind (value node "bind")
        option (value node "value")]
    (when-not (str/blank? bind)
      (if (and (#{"checkbox" "switch"} (jd/name node)) (not (str/blank? option)))
        (str bind "." option)
        bind))))

(defn- initial
  "The value a field's signal starts with, `nil` to leave it unset."
  [node]
  (cond
    (stepper? node) (or (as-number (value node "value")) (nvalue node "min" nil) 0)
    (#{"checkbox" "switch"} (jd/name node)) (when (true? (attr node "checked")) true)
    (#{"radio-group" "select"} (jd/name node)) (value node "value")
    (attr node "value") (value node "value")))

(defn- field-nodes
  "The fields under `node`, in the order of the document, not looking into a
  form of its own."
  [node]
  (mapcat (fn [child]
            (cond
              (not= :component (jd/kind child)) nil
              (component? child "form") nil
              (field-widgets (jd/name child)) [child]
              :else (field-nodes child)))
          (jd/children node)))

(defn- nest
  "A map with `v` at the dotted path `bind` (`langs.el` is under `langs`)."
  [bind v]
  (assoc-in {} (map keyword (str/split bind #"\.")) v))

(defn- signal
  "The client's name for the signal `bind` (`$name`, `$langs.el`)."
  [bind]
  (symbol (str "$" bind)))

(defn- quoted-bind
  "A bind name as a regular expression, so `.` is not any character."
  [bind]
  (str/join "\\." (str/split bind #"\.")))

(defn- post-form
  "The action a submit button runs: a POST to `action` with the signals of
  `include` (every signal there is without a form), naming the form it came
  from."
  [action form include]
  (apply list 'POST
         (if form
           (str action (if (str/includes? action "?") "&" "?") "form=" (expr/slug form))
           action)
         (when (seq include) [{:include (str "^(" (str/join "|" (map quoted-bind include)) ")$")}])))

(defn- resolve-sends
  "`pressed` with every `(send name fields)` in it as the request it posts."
  [ctx pressed]
  (let [{:keys [action form include]} (:form ctx)]
    (walk/postwalk (fn [x]
                     (if (and (seq? x) (= 'send (first x)))
                       (post-form (or action submit-url) (or (second x) form) (or (nth x 2 nil) include))
                       x))
                   pressed)))

(defn- press-action
  "What a press runs, from the source of `onpress`: nil, said as a warning,
  when it cannot be read."
  [ctx node]
  (let [src (some-> (attr node "onpress") (nth 1))]
    (when-let [e (and src (read-expr ctx src "<button onpress>"))]
      (expr/source (resolve-sends ctx e)))))

(defn- button-widget
  [ctx node]
  (let [label (or (value node "label") (not-empty (str/trim (plain node))) "")
        id (next-id ctx (str "button-" (expr/slug label)))
        {:keys [form action include]} (:form ctx)]
    (let [press (press-action ctx node)]
      [:button (cond-> {:id id :label label :halign :start}
                 (some? press) (assoc :data-on {:click press})
                 (and (nil? press) (true? (attr node "submit")))
                 (assoc :data-indicator :_busy
                        :data-attr {:sensitive "(not $_busy)"}
                        :data-on {:click (expr/source (post-form (or action submit-url) form include))}))])))

(defn- input-widget
  "An input, or a textarea (a single line, as the backends have): its entry,
  with its label beside it when it has one."
  [ctx node]
  (let [bind (bind-path node)
        _ (when (nil? bind) (warn ctx (str "<" (jd/name node) "> needs bind to send its value")))
        label (value node "label")
        placeholder (value node "placeholder")
        id (next-id ctx (str "field-" (expr/slug (or bind "field"))))]
    (into [:hbox {:id id :spacing (:inline (units ctx))}]
          (concat
           (when (not (str/blank? label)) [[:label {:id (str id "-label") :label label :valign :center}]])
           [[:entry (cond-> {:id (str id "-input") :hexpand true}
                      bind (assoc :data-bind (keyword bind))
                      (some? placeholder) (assoc :placeholder placeholder))]]))))

(defn- check-widget
  "A checkbox, or a switch as one: on or off in its signal."
  [ctx node]
  (let [bind (bind-path node)
        label (or (value node "label") (not-empty (str/trim (plain node))))]
    [:checkbutton (cond-> {:id (next-id ctx (str "field-" (expr/slug (or bind "check"))))}
                    (some? label) (assoc :label label)
                    bind (assoc :data-bind (keyword bind)))]))

(defn- choice-widget
  "A radio group or a select: one checkbox per option, the bound signal holding
  the value of the option that is on."
  [ctx node]
  (let [bind (value node "bind")
        label (value node "label")
        id (next-id ctx (str "field-" (expr/slug (or bind "choice"))))]
    (when (str/blank? bind) (warn ctx (str "<" (jd/name node) "> needs bind")))
    (into [:vbox {:id id :spacing 0}]
          (concat
           (when (not (str/blank? label)) [[:label {:id (str id "-label") :label label}]])
           (for [option (jd/children node)
                 :when (and (= :component (jd/kind option))
                            (#{"radio" "option"} (jd/name option))
                            (not (str/blank? (value option "value"))))
                 :let [v (value option "value")]]
             [:checkbutton {:id (next-id ctx (str "option-" (expr/slug (str bind "-" v))))
                            :label (or (value option "label") (not-empty (str/trim (plain option))))
                            :data-attr {:active (pr-str (list '= (signal bind) v))}
                            :data-on {:toggled (pr-str (list 'set! (signal bind) v))}}])))))

(defn- stepper-widget
  "A slider, or a number in a range: a button either side of its value."
  [ctx node]
  (let [bind (value node "bind")
        label (value node "label")
        lo (nvalue node "min" 0)
        hi (nvalue node "max" 100)
        s (signal bind)
        id (next-id ctx (str "field-" (expr/slug (or bind "step"))))]
    (when (str/blank? bind) (warn ctx (str "<" (jd/name node) "> needs bind")))
    (into [:hbox {:id id :spacing (:inline (units ctx))}]
          (concat
           (when (not (str/blank? label)) [[:label {:id (str id "-label") :label label :valign :center}]])
           [[:button {:id (str id "-less") :label "−"
                      :data-on {:click (expr/source (expr/safe (list 'set! s (list 'max lo (list 'dec s)))))}}]
            [:label {:id (str id "-value") :data-text (pr-str (list 'str s)) :width-request 4}]
            [:button {:id (str id "-more") :label "+"
                      :data-on {:click (expr/source (expr/safe (list 'set! s (list 'min hi (list 'inc s)))))}}]]))))

(defn- form-widget
  "A form: a frame around its fields, holding the signals they start with and
  the status the server has for it. Its submit buttons post its fields."
  [ctx node]
  (let [fields (field-nodes node)
        title (value node "title")
        key (expr/slug (or (value node "id") title (some bind-path fields) "form"))
        id (next-id ctx (str "form-" key))
        action (or (value node "action") submit-url)
        include (remove nil? (map bind-path fields))
        initials (reduce (fn [m f]
                           (let [b (bind-path f) v (initial f)]
                             (if (and b (some? v)) (deep-merge m (nest b v)) m)))
                         {} fields)
        sent (when-let [src (some-> (attr node "onsubmit") (nth 1))]
               (read-expr ctx src "<form onsubmit>"))
        inner (assoc ctx :form (if (and (seq? sent) (= 'send (first sent)))
                                 {:form (or (second sent) key) :action submit-url :include (nth sent 2 nil)}
                                 (do (when sent (warn ctx "<form onsubmit> takes send(name, {fields})"))
                                     {:form key :action action :include include})))
        status (get (:status ctx) key)]
    [:frame (cond-> {:id id} (not (str/blank? title)) (assoc :label title))
     (into [:vbox (with-declarations
                    ctx
                    (cond-> {:id (str id "-body") :spacing (:block (units ctx))}
                      (seq initials) (assoc :data-signals-if-missing initials))
                    (jd/children node))]
           (concat (content-of inner node)
                   (when status [[:label {:id (str id "-status") :label status}]])))]))

(defn- metric-widget
  "A figure: its label beside the value of its expression."
  [ctx node]
  (into [:hbox {:id (next-id ctx "metric") :spacing (:inline (units ctx))}]
        (concat
         (when-let [label (value node "label")] [[:label {:id (next-id ctx "metric-label") :label label}]])
         (when-let [e (and (attr node "value") (read-expr ctx (nth (attr node "value") 1) "<metric value>"))]
           [[:label {:id (next-id ctx "metric-value") :data-text (expr/source (list 'str e))}]]))))

(defn- card-widget
  [ctx node]
  (let [title (value node "title")
        id (next-id ctx (str "card-" (expr/slug (or title (plain node)))))]
    [:frame (cond-> {:id id} (not (str/blank? title)) (assoc :label title))
     (into [:vbox (with-declarations ctx {:id (str id "-body") :spacing (:block (units ctx))} (jd/children node))]
           (content-of ctx node))]))

(defn- box-widget
  "A `<row>` (side by side) or a `<column>` (one under the other)."
  [ctx node]
  (let [row? (= "row" (jd/name node))]
    (into [(if row? :hbox :vbox)
           (with-declarations ctx {:id (next-id ctx (jd/name node)) :spacing ((if row? :inline :block) (units ctx))}
                                (jd/children node))]
          (content-of ctx node))))

(defn- branch-el
  "A block of logic: `{#if …}` draws both its branches and shows the one that
  holds (just the first, always, when its condition cannot be read). `{#each …}`
  is not drawn: the client cannot repeat elements."
  [ctx node]
  (let [id (next-id ctx (str "if-" (expr/slug (jd/text node))))]
    (if (not= "if" (jd/name node))
      (warn ctx "{#each} is not drawn: the client cannot repeat elements")
      (let [[yes no] (jd/children node)
            condition (read-expr ctx (jd/text node) "a condition")
            branch (fn [suffix test node]
                     (into [:vbox (cond-> {:id (str id suffix)} test (assoc :data-show (expr/source test)))]
                           (content-of ctx node)))
            no-el (when (and condition no (seq (jd/children no)))
                    (branch "-else" (list 'not condition) no))]
        (into [:vbox {:id id}] (cond-> [(branch "-then" condition yes)] (some? no-el) (conj no-el)))))))

(defn- component-el
  [ctx node]
  (case (jd/name node)
    "form" (form-widget ctx node)
    ("input" "textarea") (if (stepper? node) (stepper-widget ctx node) (input-widget ctx node))
    ("checkbox" "switch") (check-widget ctx node)
    ("radio-group" "select") (choice-widget ctx node)
    "slider" (stepper-widget ctx node)
    "button" (button-widget ctx node)
    "card" (card-widget ctx node)
    "divider" [:separator {:id (next-id ctx "divider")}]
    "metric" (metric-widget ctx node)
    ("row" "column") (box-widget ctx node)
    (do (warn ctx (str "not drawn: <" (jd/name node) ">"))
        (into [:vbox {:id (next-id ctx (str (expr/slug (jd/name node)) "-box"))}]
              (render-nodes ctx (jd/children node))))))

;; ---- every block ----------------------------------------------------------------------------

(defn- block
  "The element for one block `node`, or nil when there is nothing to draw."
  [ctx node]
  (case (jd/kind node)
    :paragraph (inline-el ctx node "p" {})
    :heading (heading-el ctx node)
    :rule [:separator {:id (next-id ctx "hr")}]
    :code-block (code-el ctx node)
    :math-block (math-el ctx node)
    :html-block (inline-el ctx node "html" {})
    :list (list-el ctx node)
    :table (table-el ctx node)
    :component (if (declaration? node) nil (component-el ctx node))
    :logic (branch-el ctx node)
    (:quote :callout :steps :tabs :stats :pros :cons :details :sources :tab :footnotes)
    (form-el ctx node)
    :footnote (item-el ctx node (str "[" (jd/start node) "]")
                       (next-id ctx (str "footnote-" (jd/start node))))
    (do (warn ctx (str "not drawn: a " (name (jd/kind node))))
        nil)))

(defn- render-nodes
  "The elements for `nodes`, each through `block`."
  [ctx nodes]
  (into [] (keep (partial block ctx)) nodes))

;; ---- a document ---------------------------------------------------------------------------

(defn- first-title
  "The text of the document's first heading."
  [nodes]
  (some #(when (= :heading (jd/kind %)) (plain %)) nodes))

(defn analyze
  "`markdown` as a page: `{:page hiccup :title … :warnings […]}` for the client
  named by `(:backend opts)` (`:generic` unless said). `:width` is the cells a
  terminal has to draw on; `:status` maps a form's key to a line drawn under it."
  [markdown opts]
  (let [backend (get (backends (or (:width opts) 100)) (or (:backend opts) :generic))
        nodes (jd/blocks (parse markdown))
        ctx (context backend opts)]
    {:page (into [:vbox (with-declarations ctx {:id "app" :margin (:page (units ctx)) :spacing (:block (units ctx))} nodes)]
                 (render-nodes ctx (undeclared nodes)))
     :title (first-title nodes)
     :warnings @(:warnings ctx)}))

(defn render
  "The page for `markdown`, as glimmer hiccup for the datastar client."
  [markdown opts]
  (:page (analyze markdown opts)))

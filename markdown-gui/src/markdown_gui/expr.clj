(ns markdown-gui.expr
  "Generative Markdown's expressions as the EDN the datastar client evaluates.

  A document says `{count * step}`, `onpress={set(count, count + 1)}` and
  `{#if count > 3}`; the client reads `(* $count $step)`,
  `(set! $count (+ $count 1))` and `(> $count 3)`. `parse` turns the one into
  the other: a name is a signal (`$name`), `set` and `toggle` are the client's
  `set!` and `toggle!`, a function may be called when the client has it (a few
  of JavaScript's names map onto them), and `send` posts to the server, which
  `markdown-gui.render` turns into the request. What cannot be read throws
  ex-info naming the trouble, so a page can say so instead of failing later in
  the window. `literal` reads a value and nothing else."
  (:require [clojure.string :as str]
            [clojure.walk :as walk]
            [jolt.datastar.client.expr :as client]))

;; ---- reading the text ------------------------------------------------------------------

(def ^:private letters "_$ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz")
(def ^:private digits "0123456789")

(defn- digit? [c] (some? (str/index-of digits c)))
(defn- name-start? [c] (some? (str/index-of letters c)))
(defn- name-char? [c] (or (name-start? c) (digit? c)))

(def ^:private operators
  "Longest first, so `===` is read before `==`."
  ["===" "!==" "==" "!=" "&&" "||" ">=" "<=" ">" "<" "+" "-" "*" "/" "%" "!" "?" ":"])

(defn- fail
  [s message at]
  (throw (ex-info (str message " in " (pr-str s)) {:source s :at at})))

(defn- number-end
  "Where the number from `i` ends: digits, a point, and an exponent with its sign."
  [s i]
  (let [n (count s)]
    (loop [j i exponent false]
      (if (< j n)
        (let [c (nth s j)]
          (cond
            (or (digit? c) (= c \.)) (recur (inc j) exponent)
            (and (not exponent) (or (= c \e) (= c \E))) (recur (+ j 2) true)
            :else j))
        j))))

(defn- string-literal
  "The string quoted at `i` (`\"` or `'`), its escapes read: [text after-it]."
  [s i]
  (let [q (nth s i) n (count s)]
    (loop [j (inc i) out (StringBuilder.)]
      (if (>= j n)
        (fail s "unterminated string" i)
        (let [c (nth s j)]
          (cond
            (= c q) [(str out) (inc j)]
            (= c \\) (let [e (nth s (inc j) \space)]
                       (recur (+ j 2) (.append out (case e \n \newline \t \tab e))))
            :else (recur (inc j) (.append out c))))))))

(defn- tokenize
  "`s` as [kind value] tokens, ending with [:end nil]: numbers, strings,
  names, punctuation and operators."
  [s]
  (let [n (count s)]
    (loop [i 0 out []]
      (if (>= i n)
        (conj out [:end nil])
        (let [c (nth s i)]
          (cond
            (str/blank? (str c)) (recur (inc i) out)
            (digit? c) (let [j (number-end s i)
                             text (subs s i j)
                             v (or (parse-long text) (parse-double text))]
                         (if v (recur j (conj out [:number v])) (fail s (str "bad number " text) i)))
            (#{\" \'} c) (let [[text j] (string-literal s i)] (recur j (conj out [:string text])))
            (name-start? c) (let [j (loop [j i] (if (and (< j n) (name-char? (nth s j))) (recur (inc j)) j))]
                               (recur j (conj out [:name (symbol (subs s i j))])))
            (#{\( \) \[ \] \{ \} \, \.} c) (recur (inc i) (conj out [:punct c]))
            :else (if-let [op (some #(when (str/starts-with? (subs s i) %) %) operators)]
                    (recur (+ i (count op)) (conj out [:op op]))
                    (fail s (str "unexpected character " (pr-str c)) i))))))))

;; ---- reading the forms -----------------------------------------------------------------

(declare expression)

(defn- token-at [toks i] (nth toks i [:end nil]))

(defn- op-at? [toks i op]
  (let [[k v] (token-at toks i)] (and (= :op k) (= op v))))

(defn- punct-at? [toks i p]
  (let [[k v] (token-at toks i)] (and (= :punct k) (= p v))))

(defn- expect
  "The index after the token `what` names at `i`, or an error."
  [s toks i k v what]
  (if (let [[kk vv] (token-at toks i)] (and (= k kk) (= v vv)))
    (inc i)
    (fail s (str "expected " what) i)))

(defn- signal
  "The client's name for the signal `name`."
  [name]
  (symbol (str "$" name)))

(def ^:private method-names
  "A method called on a value, as the client's function."
  '{includes includes? startsWith starts-with? endsWith ends-with?
    toUpperCase upper-case toLowerCase lower-case trim trim})

(def ^:private functions
  "JavaScript's names for functions the client has, and the client's own for
  its actions."
  '{set set! toggle toggle!
    String str parseInt parse-number parseFloat parse-number Number parse-number
    isNil nil?})

(def ^:private maths
  "What `Math.` has, as the client's function."
  '{abs abs round round floor floor ceil ceil max max min min})

(defn- known?
  "Whether the client can call `f`."
  [f]
  (or (contains? client/functions f) (#{'set! 'toggle!} f)))

(defn- send-form
  "`send(name, {fields})` as `(send name [fields])`: what the renderer turns
  into the request."
  [_ args]
  (let [[a b] args
        m (if (string? a) b a)]
    (list 'send (when (string? a) a) (when (map? m) (mapv name (keys m))))))

(defn- call
  [s f args]
  (let [g (get functions f f)]
    (cond
      (= 'send f) (send-form s args)
      (known? g) (apply list g args)
      :else (fail s (str "unknown function " f) 0))))

(defn- method-call
  [s receiver method args]
  (if (= '$Math receiver)
    (if-let [g (maths method)]
      (apply list g args)
      (fail s (str "unknown function Math." method) 0))
    (if-let [g (get method-names method)]
      (apply list g receiver args)
      (fail s (str "unknown method " method) 0))))

(defn- arguments
  "The expressions up to the bracket `close` (`)` or `]`): [values after-it]."
  [s toks i close]
  (if (punct-at? toks i close)
    [[] (inc i)]
    (loop [xs [] i i]
      (let [[x j] (expression s toks i)]
        (cond
          (punct-at? toks j \,) (recur (conj xs x) (inc j))
          (punct-at? toks j close) [(conj xs x) (inc j)]
          :else (fail s (str "expected , or " close) j))))))

(defn- object
  "An object literal `{a, b: c}` as a map, its keys keywords: [map after-it]."
  [s toks i]
  (if (punct-at? toks i \})
    [{} (inc i)]
    (loop [m {} i i]
      (let [[k v] (token-at toks i)]
        (when-not (= k :name) (fail s "expected a name" i))
        (let [[x j] (if (op-at? toks (inc i) ":")
                      (expression s toks (+ i 2))
                      [(signal v) (inc i)])]
          (cond
            (punct-at? toks j \,) (recur (assoc m (keyword v) x) (inc j))
            (punct-at? toks j \}) [(assoc m (keyword v) x) (inc j)]
            :else (fail s "expected , or }" j)))))))

(defn- primary
  [s toks i]
  (let [[k v] (token-at toks i)]
    (case k
      :number [v (inc i)]
      :string [v (inc i)]
      ;; matched by name: `true` reads as the boolean, not as a symbol
      :name (case (name v)
              "true" [true (inc i)]
              "false" [false (inc i)]
              ("nil" "null") [nil (inc i)]
              [(signal v) (inc i)])
      :punct (case v
               \( (let [[x j] (expression s toks (inc i))]
                    [x (expect s toks j :punct \) "a ) to close (")])
               \[ (let [[xs j] (arguments s toks (inc i) \])]
                    [(vec xs) j])
               \{ (object s toks (inc i))
               (fail s (str "unexpected " v) i))
      (fail s (if (= k :end) "unexpected end" (str "unexpected " (pr-str v))) i))))

(defn- field
  "`a.b` of the signal `a`, as the signal `a.b`."
  [x field]
  (if (and (symbol? x) (str/starts-with? (name x) "$"))
    (symbol (str (name x) "." field))
    (fail (str x "." field) (str "a field of " x ", which is not a signal") 0)))

(defn- postfix
  [s toks i]
  (loop [[x i] (primary s toks i)]
    (cond
      (punct-at? toks i \() (let [[xs j] (arguments s toks (inc i) \))]
                              (when-not (symbol? x) (fail s "expected a function name" i))
                              (recur [(call s (symbol (subs (name x) 1)) xs) j]))
      (punct-at? toks i \.) (let [[k v] (token-at toks (inc i))]
                              (when-not (= k :name) (fail s "expected a name after ." i))
                              (if (punct-at? toks (+ i 2) \()
                                (let [[xs j] (arguments s toks (+ i 3) \))]
                                  (recur [(method-call s x v xs) j]))
                                (recur [(if (= 'length v) (list 'count x) (field x v)) (+ i 2)])))
      (punct-at? toks i \[) (let [[at j] (expression s toks (inc i))]
                              (recur [(list 'get x at) (expect s toks j :punct \] "a ]")]))
      :else [x i])))

(defn- unary
  [s toks i]
  (cond
    (op-at? toks i "!") (let [[x j] (unary s toks (inc i))] [(list 'not x) j])
    (op-at? toks i "-") (let [[x j] (unary s toks (inc i))] [(list '- x) j])
    (op-at? toks i "+") (unary s toks (inc i))
    :else (postfix s toks i)))

;; `+` joins when text is being added, as it does where the document is written.
(defn- join
  [x y]
  (if (and (seq? x) (= 'str (first x)))
    (apply list 'str (concat (rest x) [y]))
    (list 'str x y)))

(defn- sum
  [x y]
  (if (or (string? x) (string? y) (and (seq? x) (= 'str (first x))))
    (join x y)
    (list '+ x y)))

(def ^:private comparison {">" '> "<" '< ">=" '>= "<=" '<=})
(def ^:private equality {"==" '= "===" '= "!=" 'not= "!==" 'not=})
(def ^:private product {"*" '* "/" '/ "%" 'mod})

(defn- binary
  "A chain of the operators `ops` (all at one precedence, left to right) over
  what `next` reads: [form after-it]."
  [s toks i ops emit next]
  (loop [[x i] (next s toks i)]
    (if-let [op (some #(when (op-at? toks i %) %) ops)]
      (let [[y j] (next s toks (inc i))]
        (recur [(emit op x y) j]))
      [x i])))

(defn- chain
  "`&&` and `||`: `(and a b c)`, however many."
  [s toks i op f next]
  (loop [[x i] (next s toks i)]
    (if (op-at? toks i op)
      (let [[y j] (next s toks (inc i))]
        (recur [(if (and (seq? x) (= f (first x)))
                  (apply list f (concat (rest x) [y]))
                  (list f x y))
                j]))
      [x i])))

(defn- product-expr [s toks i]
  (binary s toks i ["*" "/" "%"] (fn [op x y] (list (product op) x y)) unary))

(defn- sum-expr [s toks i]
  (binary s toks i ["+" "-"] (fn [op x y] (if (= op "+") (sum x y) (list '- x y))) product-expr))

(defn- comparison-expr [s toks i]
  (binary s toks i [">" "<" ">=" "<="] (fn [op x y] (list (comparison op) x y)) sum-expr))

(defn- equality-expr [s toks i]
  (binary s toks i ["==" "===" "!=" "!=="] (fn [op x y] (list (equality op) x y)) comparison-expr))

(defn- and-expr [s toks i] (chain s toks i "&&" 'and equality-expr))

(defn- or-expr [s toks i] (chain s toks i "||" 'or and-expr))

(defn- expression
  [s toks i]
  (let [[c j] (or-expr s toks i)]
    (if (op-at? toks j "?")
      (let [[a k] (expression s toks (inc j))
            k (expect s toks k :op ":" "a : in a ? b : c")
            [b l] (expression s toks k)]
        [(list 'if c a b) l])
      [c j])))

;; ---- reading a source -------------------------------------------------------------------

(defn parse
  "Expression source `s` as the form the client evaluates. Throws ex-info
  naming what could not be read."
  [source]
  (let [s (str source)
        toks (tokenize s)
        [x i] (expression s toks 0)]
    (if (= :end (first (token-at toks i)))
      x
      (fail s (str "unexpected " (pr-str (second (token-at toks i)))) i))))

(def ^:private numeric
  "The client's functions that want a number."
  '#{> < >= <= + - * / quot rem mod inc dec max min abs round floor ceil
     zero? pos? neg? even? odd?})

(defn safe
  "`form` with every signal read in a numeric position defaulting to 0 when it
  is unset. A page is first drawn before the client has mounted the signals its
  `data-signals` start, so `(> $count 2)` would fail that first draw; as in the
  JavaScript the expressions are written in, an unset value is no reason to
  fail."
  [form]
  (walk/postwalk
   (fn [x]
     (if (and (seq? x) (numeric (first x)))
       (apply list (first x)
              (map (fn [a] (if (client/signal-symbol? a) (list 'or a 0) a)) (rest x)))
       x))
   form))

(defn- value?
  "Whether `x` is a value the client can hold as a signal: text, a number, a
  boolean, nil, a vector or a map of them."
  [x]
  (cond
    (map? x) (every? (fn [[k v]] (and (or (keyword? k) (string? k)) (value? v))) x)
    (vector? x) (every? value? x)
    :else (not (or (seq? x) (symbol? x)))))

(defn literal
  "What expression source `s` says as a value: text, a number, a boolean, nil,
  a vector or a map of those. nil when it says anything else (a signal, a call)
  or cannot be read."
  [source]
  (try
    (let [x (parse source)]
      (when (value? x) x))
    (catch Exception _ nil)))

(defn source
  "`form` as the text the client reads it from (the page travels as JSON, where
  an expression is a string)."
  [form]
  (pr-str form))

(defn slug
  "The letters and digits of `s`, lowercased and dashed, to name a thing by what
  it says."
  [s]
  (let [s (-> (str/lower-case (str s))
              (str/replace #"[^a-z0-9]+" "-")
              (str/replace #"^-+|-+$" ""))]
    (if (pos? (count s)) (subs s 0 (min 40 (count s))) "x")))

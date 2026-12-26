(ns markdown-gui.expr-test
  (:require [clojure.test :refer [deftest is testing]]
            [markdown-gui.expr :as expr]))

(deftest literals-are-read
  (is (= 1 (expr/parse "1")))
  (is (= 2.5 (expr/parse "2.5")))
  (is (= 1000.0 (expr/parse "1e3")))
  (is (= "hi" (expr/parse "\"hi\"")))
  (is (= "it's" (expr/parse "'it\\'s'")))
  (is (= "a\nb" (expr/parse "\"a\\nb\"")))
  (is (true? (expr/parse "true")))
  (is (false? (expr/parse "false")))
  (is (nil? (expr/parse "null")))
  (is (= [1 2] (expr/parse "[1, 2]")))
  (is (= [] (expr/parse "[]")))
  (is (= {:a 1 :b "x"} (expr/parse "{a: 1, b: \"x\"}"))))

(deftest a-name-is-a-signal
  (is (= '$count (expr/parse "count")))
  (is (= '$user.name (expr/parse "user.name")))
  (is (= '$a.b.c (expr/parse "a.b.c")))
  (is (= '$_open (expr/parse "_open"))))

(deftest arithmetic-and-comparison
  (is (= '(* $count $step) (expr/parse "count * step")))
  (is (= '(+ $count 1) (expr/parse "count + 1")))
  (is (= '(+ (- $a $b) $c) (expr/parse "a - b + c")))
  (is (= '(- $a (+ $b $c)) (expr/parse "a - (b + c)")))
  (is (= '(- $a) (expr/parse "-a")))
  (is (= '(mod $a 2) (expr/parse "a % 2")))
  (is (= '(> $count 3) (expr/parse "count > 3")))
  (is (= '(<= $a 10) (expr/parse "a <= 10")))
  (is (= '(= $a $b) (expr/parse "a === b")))
  (is (= '(= $a $b) (expr/parse "a == b")))
  (is (= '(not= $a $b) (expr/parse "a != b"))))

(deftest logic-and-choice
  (is (= '(and $a $b $c) (expr/parse "a && b && c")))
  (is (= '(or $a (not $b)) (expr/parse "a || !b")))
  (is (= '(if $c $a $b) (expr/parse "c ? a : b")))
  (is (= '(if $c $a nil) (expr/parse "c ? a : null"))))

(deftest a-plus-with-text-joins
  (is (= '(str "Total: " $total) (expr/parse "\"Total: \" + total")))
  (is (= '(str $first " " $last) (expr/parse "first + \" \" + last")))
  (is (= '(+ $a $b) (expr/parse "a + b"))))

(deftest calls
  (is (= '(set! $count (+ $count 1)) (expr/parse "set(count, count + 1)")))
  (is (= '(toggle! $open) (expr/parse "toggle(open)")))
  (is (= '(str $a " " $b) (expr/parse "String(a, \" \", b)")))
  (is (= '(round (/ $x 2)) (expr/parse "Math.round(x / 2)")))
  (is (= '(max 0 $x) (expr/parse "Math.max(0, x)")))
  (is (= '(abs $x) (expr/parse "Math.abs(x)")))
  (is (= '(parse-number $s) (expr/parse "parseInt(s)")))
  (is (= '(includes? $s "x") (expr/parse "s.includes(\"x\")")))
  (is (= '(starts-with? $s "x") (expr/parse "s.startsWith(\"x\")")))
  (is (= '(upper-case $s) (expr/parse "s.toUpperCase()")))
  (is (= '(count $xs) (expr/parse "xs.length")))
  (is (= '(get $xs 0) (expr/parse "xs[0]")))
  (is (= '(get $m "k") (expr/parse "m[\"k\"]")))
  (is (= '(keyword "a") (expr/parse "keyword(\"a\")")))
  (is (= '(not $x) (expr/parse "not(x)")))
  (is (= '(nil? $x) (expr/parse "isNil(x)"))))

(deftest sending
  (is (= '(send "Profile" ["name" "age"]) (expr/parse "send(\"Profile\", { name, age })")))
  (is (= '(send "Profile" ["name"]) (expr/parse "send(\"Profile\", { name: name })")))
  (is (= '(send "Profile" nil) (expr/parse "send(\"Profile\")")))
  (is (= '(send nil ["name"]) (expr/parse "send({ name })")))
  (is (= '(send nil nil) (expr/parse "send()"))))

(deftest what-cannot-be-read-is-said
  (is (thrown-with-msg? Exception #"unexpected end" (expr/parse "count +")))
  (is (thrown-with-msg? Exception #"unknown function alert" (expr/parse "alert(1)")))
  (is (thrown-with-msg? Exception #"unexpected character" (expr/parse "a # b")))
  (is (thrown-with-msg? Exception #"expected , or" (expr/parse "max(1, 2"))))

(deftest a-literal-is-a-value-and-nothing-else
  (is (= 10 (expr/literal "10")))
  (is (= "Ann" (expr/literal "\"Ann\"")))
  (is (= [1 2 3] (expr/literal "[1, 2, 3]")))
  (is (= {:a 1 :b "x"} (expr/literal "{a: 1, b: \"x\"}")))
  (is (nil? (expr/literal "count")))
  (is (nil? (expr/literal "count + 1")))
  (is (nil? (expr/literal "what ever"))))

(deftest a-signal-read-in-a-numeric-position-may-be-unset
  (is (= '(> (or $count 0) 2) (expr/safe (expr/parse "count > 2"))))
  (is (= '(* (or $count 0) (or $step 0)) (expr/safe (expr/parse "count * step"))))
  (is (= '(set! $count (+ (or $count 0) 1)) (expr/safe (expr/parse "set(count, count + 1)"))))
  (is (= '(if $c $a $b) (expr/safe (expr/parse "c ? a : b"))) "a condition is truthy as nil")
  (is (= '(= $size "s") (expr/safe (expr/parse "size == \"s\""))) "comparison of text is left alone")
  (is (= '(+ (str $a) 1) (expr/safe '(+ (str $a) 1))) "only a bare signal read is defaulted"))

(deftest signals-are-named-for-the-client
  (is (= "$name" (expr/source '$name)))
  (is (= "(str $a \" \")" (expr/source '(str $a " ")))))

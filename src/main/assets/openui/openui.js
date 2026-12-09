/*
 * A small interpreter for OpenUI Lang (https://www.openui.com/docs/openui-lang/specification),
 * written for the WebView of eid.chat. It has no dependencies and loads nothing from the network.
 *
 * Supported: statements `name = Expression` (the last definition wins, references may point
 * forward), the entry statement `root`, strings, numbers, booleans, null, arrays, objects,
 * references, `$variables`, member access (plucking on arrays), ternaries, the binary and unary
 * operators, component calls with positional arguments, the built-in functions (@Count, @Sum,
 * @Avg, @Mean, @Median, @Quantile, @Std, @Var, @Corr, @Min, @Max, @First, @Last, @Filter, @Sort,
 * @Round, @Abs, @Floor, @Ceil, @Each) and the
 * actions @ToAssistant, @OpenUrl, @Set, @Reset, custom actions and Action([...]).
 *
 * Not supported: Query and Mutation (there are no tools to call); they evaluate to null.
 *
 * Text of a program is only ever put into the page with textContent, never as HTML.
 */
(function (global) {
  'use strict';

  // ---- tokens ----

  var PUNCT = ['==', '!=', '>=', '<=', '&&', '||', '(', ')', '[', ']', '{', '}', ',', ':', '.',
    '?', '+', '-', '*', '/', '%', '>', '<', '!', '='];

  function tokenize(src) {
    var tokens = [], i = 0, n = src.length;
    while (i < n) {
      var c = src[i];
      if (c === '\n') { tokens.push({t: 'nl'}); i++; continue; }
      if (c === ' ' || c === '\t' || c === '\r') { i++; continue; }
      if (c === '/' && src[i + 1] === '/') { while (i < n && src[i] !== '\n') i++; continue; }
      if (c === '"') {
        var j = i + 1, s = '';
        while (j < n && src[j] !== '"') {
          if (src[j] === '\\' && j + 1 < n) {
            var e = src[j + 1];
            if (e === 'n') s += '\n'; else if (e === 't') s += '\t';
            else if (e === 'u' && /^[0-9a-fA-F]{4}$/.test(src.substr(j + 2, 4))) {
              s += String.fromCharCode(parseInt(src.substr(j + 2, 4), 16)); j += 4;
            } else s += e;
            j += 2;
          } else { s += src[j++]; }
        }
        if (j >= n) throw new Error('unterminated string');
        tokens.push({t: 'str', v: s}); i = j + 1; continue;
      }
      var m = /^[0-9]+(\.[0-9]+)?/.exec(src.slice(i));
      if (m) { tokens.push({t: 'num', v: parseFloat(m[0])}); i += m[0].length; continue; }
      m = /^[@$]?[A-Za-z_][A-Za-z0-9_]*/.exec(src.slice(i));
      if (m) { tokens.push({t: 'id', v: m[0]}); i += m[0].length; continue; }
      var p = null;
      for (var k = 0; k < PUNCT.length; k++) {
        if (src.startsWith(PUNCT[k], i)) { p = PUNCT[k]; break; }
      }
      if (!p) throw new Error('unexpected character ' + c);
      tokens.push({t: 'p', v: p}); i += p.length;
    }
    return tokens;
  }

  /** Splits the text into statements: a line ends a statement unless a bracket is open. */
  function splitStatements(src) {
    var lines = src.split('\n'), out = [], cur = '', depth = 0, inStr = false;
    for (var l = 0; l < lines.length; l++) {
      var line = lines[l];
      for (var i = 0; i < line.length; i++) {
        var c = line[i];
        if (inStr) { if (c === '\\') i++; else if (c === '"') inStr = false; continue; }
        if (c === '"') inStr = true;
        else if (c === '/' && line[i + 1] === '/') { line = line.slice(0, i); break; }
        else if (c === '(' || c === '[' || c === '{') depth++;
        else if (c === ')' || c === ']' || c === '}') depth--;
      }
      inStr = false; // a string does not span lines
      cur += (cur ? '\n' : '') + line;
      if (depth <= 0) { if (cur.trim()) out.push(cur); cur = ''; depth = 0; }
    }
    // an unfinished statement at the end is dropped: the text may still be streaming
    return out;
  }

  // ---- parser ----

  function Parser(tokens) { this.k = tokens.filter(function (t) { return t.t !== 'nl'; }); this.i = 0; }
  Parser.prototype.peek = function (v) {
    var t = this.k[this.i];
    return t && t.t === 'p' && t.v === v;
  };
  Parser.prototype.eat = function (v) {
    if (!this.peek(v)) throw new Error('expected ' + v);
    this.i++;
  };
  Parser.prototype.list = function (close) {
    var items = [];
    while (!this.peek(close)) {
      items.push(this.expr());
      if (this.peek(',')) this.i++; else break;
    }
    this.eat(close);
    return items;
  };
  Parser.prototype.expr = function () {
    var cond = this.binary(0);
    if (this.peek('?')) {
      this.i++;
      var a = this.expr(); this.eat(':');
      return {k: 'tern', c: cond, a: a, b: this.expr()};
    }
    return cond;
  };
  var LEVELS = [['||'], ['&&'], ['==', '!='], ['>', '<', '>=', '<='], ['+', '-'], ['*', '/', '%']];
  Parser.prototype.binary = function (level) {
    if (level >= LEVELS.length) return this.unary();
    var left = this.binary(level + 1);
    for (;;) {
      var t = this.k[this.i];
      if (!t || t.t !== 'p' || LEVELS[level].indexOf(t.v) < 0) return left;
      this.i++;
      left = {k: 'bin', op: t.v, a: left, b: this.binary(level + 1)};
    }
  };
  Parser.prototype.unary = function () {
    if (this.peek('!') || this.peek('-')) {
      var op = this.k[this.i++].v;
      return {k: 'un', op: op, a: this.unary()};
    }
    var e = this.primary();
    while (this.peek('.')) {
      this.i++;
      var t = this.k[this.i++];
      if (!t || t.t !== 'id') throw new Error('expected a name after .');
      e = {k: 'member', o: e, n: t.v};
    }
    return e;
  };
  Parser.prototype.primary = function () {
    var t = this.k[this.i++];
    if (!t) throw new Error('unexpected end');
    if (t.t === 'str' || t.t === 'num') return {k: 'lit', v: t.v};
    if (t.t === 'p' && t.v === '(') { var e = this.expr(); this.eat(')'); return e; }
    if (t.t === 'p' && t.v === '[') return {k: 'arr', items: this.list(']')};
    if (t.t === 'p' && t.v === '{') {
      var pairs = [];
      while (!this.peek('}')) {
        var key = this.k[this.i++];
        if (!key || (key.t !== 'id' && key.t !== 'str')) throw new Error('expected a key');
        this.eat(':');
        pairs.push([key.v, this.expr()]);
        if (this.peek(',')) this.i++; else break;
      }
      this.eat('}');
      return {k: 'obj', pairs: pairs};
    }
    if (t.t === 'id') {
      if (t.v === 'true') return {k: 'lit', v: true};
      if (t.v === 'false') return {k: 'lit', v: false};
      if (t.v === 'null') return {k: 'lit', v: null};
      if (this.peek('(')) { this.i++; return {k: 'call', n: t.v, args: this.list(')')}; }
      return {k: 'ref', n: t.v};
    }
    throw new Error('unexpected ' + t.v);
  };

  /** Parses a program. Returns {statements: {name: ast}, order: [names], errors: []}. */
  function parse(src) {
    var statements = {}, order = [], errors = [];
    var texts = splitStatements(src);
    texts.forEach(function (text, index) {
      try {
        var p = new Parser(tokenize(text));
        var name = p.k[p.i++];
        if (!name || name.t !== 'id' || name.v[0] === '@') throw new Error('expected a name');
        p.eat('=');
        var ast = p.expr();
        if (p.i < p.k.length) throw new Error('unexpected text after the expression');
        if (!(name.v in statements)) order.push(name.v);
        statements[name.v] = ast; // the last definition wins
      } catch (e) {
        // the last statement may still be streaming
        var unfinished = e.message === 'unterminated string' || e.message === 'unexpected end';
        if (index === texts.length - 1 && unfinished) return;
        errors.push({code: 'parse-failed', message: e.message, source: text.slice(0, 80)});
      }
    });
    return {statements: statements, order: order, errors: errors};
  }

  // ---- evaluation ----

  var ACTIONS_BUILTIN = {'@ToAssistant': 1, '@OpenUrl': 1, '@Set': 1, '@Reset': 1, '@Run': 1};
  var COMPARE = {
    '==': function (a, b) { return a == b; }, '!=': function (a, b) { return a != b; },
    '>': function (a, b) { return a > b; }, '<': function (a, b) { return a < b; },
    '>=': function (a, b) { return a >= b; }, '<=': function (a, b) { return a <= b; },
    'contains': function (a, b) { return String(a).indexOf(String(b)) >= 0; }
  };
  function nums(a) {
    return (Array.isArray(a) ? a : []).filter(function (x) { return x !== null && x !== '' && typeof x !== 'object'; })
      .map(Number).filter(function (x) { return isFinite(x); });
  }
  function mean(v) { return v.length ? v.reduce(function (a, b) { return a + b; }, 0) / v.length : 0; }
  /** The variance of a sample (n - 1). */
  function variance(v) {
    if (v.length < 2) return 0;
    var m = mean(v);
    return v.reduce(function (a, x) { return a + (x - m) * (x - m); }, 0) / (v.length - 1);
  }
  function sd(v) { return Math.sqrt(variance(v)); }
  function sorted(v) { return v.slice().sort(function (a, b) { return a - b; }); }
  /** The quantile of sorted numbers, interpolated linearly between the neighbours. */
  function quantile(v, p) {
    if (!v.length) return null;
    var h = (v.length - 1) * Math.max(0, Math.min(1, p)), lo = Math.floor(h), hi = Math.ceil(h);
    return v[lo] + (v[hi] - v[lo]) * (h - lo);
  }
  var FUNCTIONS = {
    '@Count': function (a) { return Array.isArray(a) ? a.length : 0; },
    '@Sum': function (a) { return nums(a).reduce(function (x, y) { return x + y; }, 0); },
    '@Avg': function (a) { return mean(nums(a)); },
    '@Mean': function (a) { return mean(nums(a)); },
    '@Median': function (a) { return quantile(sorted(nums(a)), .5); },
    '@Quantile': function (a, p) { return quantile(sorted(nums(a)), Number(p)); },
    '@Std': function (a) { return sd(nums(a)); },
    '@Var': function (a) { return variance(nums(a)); },
    '@Corr': function (a, b) {
      var x = [], y = [];
      (Array.isArray(a) ? a : []).forEach(function (v, i) {
        var w = Array.isArray(b) ? b[i] : null;
        if (v != null && w != null && isFinite(Number(v)) && isFinite(Number(w))) { x.push(Number(v)); y.push(Number(w)); }
      });
      var mx = mean(x), my = mean(y), sxy = 0, sxx = 0, syy = 0;
      x.forEach(function (v, i) { sxy += (v - mx) * (y[i] - my); sxx += (v - mx) * (v - mx); syy += (y[i] - my) * (y[i] - my); });
      return sxx && syy ? sxy / Math.sqrt(sxx * syy) : null;
    },
    '@Min': function (a) { var v = nums(a); return v.length ? Math.min.apply(null, v) : null; },
    '@Max': function (a) { var v = nums(a); return v.length ? Math.max.apply(null, v) : null; },
    '@First': function (a) { return Array.isArray(a) && a.length ? a[0] : null; },
    '@Last': function (a) { return Array.isArray(a) && a.length ? a[a.length - 1] : null; },
    '@Filter': function (a, field, op, value) {
      var f = COMPARE[op];
      if (!Array.isArray(a) || !f) return [];
      return a.filter(function (x) { return x != null && f(x[field], value); });
    },
    '@Sort': function (a, field, direction) {
      if (!Array.isArray(a)) return [];
      var sign = direction === 'desc' ? -1 : 1;
      return a.slice().sort(function (x, y) {
        var p = x == null ? null : x[field], q = y == null ? null : y[field];
        return p < q ? -sign : p > q ? sign : 0;
      });
    },
    '@Round': function (x, d) { var f = Math.pow(10, d || 0); return Math.round(x * f) / f; },
    '@Abs': Math.abs, '@Floor': Math.floor, '@Ceil': Math.ceil
  };

  function Runtime(program, library) {
    this.program = program;
    this.library = library;
    this.errors = program.errors.slice();
    this.state = {};
    this.defaults = {};
    // the declarations of the state are evaluated once
    for (var name in program.statements) {
      if (name[0] === '$') {
        this.defaults[name] = this.evaluate(program.statements[name], {}, []);
        this.state[name] = this.defaults[name];
      }
    }
  }

  Runtime.prototype.error = function (code, message) { this.errors.push({code: code, message: message}); };

  /** @param scope variables of @Each; @param stack names being resolved, against cycles */
  Runtime.prototype.evaluate = function (ast, scope, stack) {
    var self = this;
    function ev(a) { return self.evaluate(a, scope, stack); }
    switch (ast.k) {
      case 'lit': return ast.v;
      case 'arr':
        // unresolved references and invalid components are dropped from arrays; the data of a
        // chart or of a column keeps its gaps, so that a missing value does not move the others
        if (this.raw) return ast.items.map(function (a) { var v = ev(a); return v === undefined ? null : v; });
        return ast.items.map(ev).filter(function (v) { return v !== undefined && v !== null; });
      case 'obj':
        var o = {};
        ast.pairs.forEach(function (p) { o[p[0]] = ev(p[1]); });
        return o;
      case 'ref':
        if (ast.n in scope) return scope[ast.n];
        if (ast.n[0] === '$') return ast.n in this.state ? this.state[ast.n] : null;
        if (!(ast.n in this.program.statements) || stack.indexOf(ast.n) >= 0) return null;
        var value = this.evaluate(this.program.statements[ast.n], {}, stack.concat(ast.n));
        // a component knows the statement that defines it: the host gets it as the id of a button
        if (value && value.__component && !value.__id) value.__id = ast.n;
        return value;
      case 'member':
        var obj = ev(ast.o);
        if (Array.isArray(obj)) return obj.map(function (x) { return x == null ? null : x[ast.n]; });
        return obj == null || typeof obj !== 'object' ? null : (ast.n in obj ? obj[ast.n] : null);
      case 'tern': return ev(ast.c) ? ev(ast.a) : ev(ast.b);
      case 'un': return ast.op === '!' ? !ev(ast.a) : -ev(ast.a);
      case 'bin':
        if (ast.op === '&&') return ev(ast.a) && ev(ast.b);
        if (ast.op === '||') return ev(ast.a) || ev(ast.b);
        var a = ev(ast.a), b = ev(ast.b);
        try {
          switch (ast.op) {
            case '+': return a + b; case '-': return a - b; case '*': return a * b;
            case '/': return a / b; case '%': return a % b;
            default: return COMPARE[ast.op](a, b);
          }
        } catch (e) { this.error('runtime-error', e.message); return null; }
      case 'call': return this.call(ast, scope, stack);
    }
    return null;
  };

  Runtime.prototype.call = function (ast, scope, stack) {
    var self = this, name = ast.n;
    function ev(a) { return self.evaluate(a, scope, stack); }
    if (name === 'Action') {
      var steps = [];
      (function flatten(v) {
        if (Array.isArray(v)) v.forEach(flatten);
        else if (v && v.__action) steps.push.apply(steps, v.steps);
      })(ast.args.length ? ev(ast.args[0]) : []);
      return {__action: true, steps: steps};
    }
    if (name === 'Query' || name === 'Mutation') {
      this.error('inline-reserved', name + ' is not supported');
      return name === 'Query' && ast.args[2] ? ev(ast.args[2]) : null;
    }
    if (name === '@Each') {
      var list = ev(ast.args[0]), varName = ast.args[1] && ev(ast.args[1]);
      if (!Array.isArray(list) || typeof varName !== 'string' || !ast.args[2]) return [];
      return list.map(function (item) {
        var inner = Object.assign({}, scope);
        inner[varName] = item;
        return self.evaluate(ast.args[2], inner, stack);
      }).filter(function (v) { return v != null; });
    }
    if (name[0] === '@') {
      if (FUNCTIONS[name]) {
        try { return FUNCTIONS[name].apply(null, ast.args.map(ev)); }
        catch (e) { this.error('runtime-error', e.message); return null; }
      }
      // an action: the arguments are evaluated when it runs
      if (!ACTIONS_BUILTIN[name] && !/^@[A-Z]/.test(name)) {
        this.error('unknown-function', name);
        return null;
      }
      return {__action: true, steps: [{name: name, args: ast.args, scope: scope}]};
    }
    var def = this.library[name];
    if (!def) { this.error('unknown-component', name); return null; }
    var args = ast.args;
    if (args.length > def.props.length) {
      this.error('excess-args', name);
      args = args.slice(0, def.props.length);
    }
    var props = {};
    for (var i = 0; i < def.props.length; i++) {
      var p = def.props[i];
      // a bound `$variable` is passed by name so that the component can write to it
      if (p.bind && args[i] && args[i].k === 'ref' && args[i].n[0] === '$') {
        props[p.name] = {__state: args[i].n};
        continue;
      }
      if (p.raw) this.raw = (this.raw || 0) + 1;
      var v = i < args.length ? ev(args[i]) : null;
      if (p.raw) this.raw--;
      if (v === undefined) v = null;
      if (v === null && p.required) {
        this.error(i < args.length ? 'null-required' : 'missing-required', name + '.' + p.name);
        return null;
      }
      props[p.name] = v;
    }
    return {__component: name, props: props};
  };

  /** The value of the entry statement, null if there is none. */
  Runtime.prototype.root = function () {
    var s = this.program.statements, name = 'root';
    if (!s.root) {
      name = null;
      for (var i = 0; i < this.program.order.length; i++) {
        var ast = s[this.program.order[i]];
        if (ast.k === 'call' && ast.n === this.library.__root) { name = this.program.order[i]; break; }
      }
      this.error('no-root', name ? 'using ' + name : 'nothing to render');
      if (!name) return null;
    }
    var v = this.evaluate(s[name], {}, [name]);
    return v && v.__component ? v : null;
  };

  /** Runs an action. Returns the events for the host; @Set and @Reset change the state. */
  Runtime.prototype.run = function (action, label) {
    var self = this, events = [], changed = false;
    if (!action || !action.__action) return {events: events, changed: false};
    action.steps.forEach(function (step) {
      var args = step.args;
      function ev(a) { return a ? self.evaluate(a, step.scope || {}, []) : null; }
      if (step.name === '@Set') {
        if (args[0] && args[0].k === 'ref' && args[0].n[0] === '$') {
          self.state[args[0].n] = ev(args[1]); changed = true;
        }
      } else if (step.name === '@Reset') {
        args.forEach(function (a) {
          if (a.k === 'ref' && a.n in self.defaults) { self.state[a.n] = self.defaults[a.n]; changed = true; }
        });
      } else if (step.name === '@Run') {
        self.error('inline-reserved', '@Run is not supported');
      } else if (step.name === '@ToAssistant') {
        events.push({type: 'continue_conversation', params: {message: ev(args[0]), context: ev(args[1])}});
      } else if (step.name === '@OpenUrl') {
        events.push({type: 'open_url', params: {url: ev(args[0])}});
      } else {
        events.push({type: step.name.slice(1), params: {args: args.map(ev)}});
      }
    });
    events.forEach(function (e) {
      e.humanFriendlyMessage = label || '';
      e.formState = Object.assign({}, self.state);
    });
    return {events: events, changed: changed};
  };

  // ---- the library of components ----

  /** Links in a text: `[label](url)` as in Markdown, and addresses of the web written out. */
  var LINK = /\[([^\]\n]+)\]\(\s*((?:https?:\/\/|www\.)[^\s)]+)\s*\)|((?:https?:\/\/|www\.)[^\s<>"']+)/g;

  /** The address as the host opens it, null if it is none of the web. */
  function webUrl(v) {
    var url = String(v == null ? '' : v).trim();
    if (/^www\./i.test(url) || /^[a-z0-9-]+(\.[a-z0-9-]+)+(\/\S*)?$/i.test(url)) url = 'https://' + url;
    return /^https?:\/\/\S+$/i.test(url) ? url : null;
  }

  function linkEl(tag, cls, label, url) {
    var e = document.createElement(tag);
    e.className = cls;
    e.textContent = String(label);
    e.__openUrl = url;
    return e;
  }

  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text == null) return e;
    text = typeof text === 'object' ? display(text) : String(text);
    LINK.lastIndex = 0;
    if (tag === 'button' || !LINK.test(text)) { e.textContent = text; return e; }
    // text with links: the links can be tapped
    var last = 0, m;
    LINK.lastIndex = 0;
    while ((m = LINK.exec(text))) {
      var raw = m[2] || m[3], label = m[1] || raw, end = m.index + m[0].length;
      if (!m[1]) {
        // punctuation after an address belongs to the sentence
        var cut = raw.replace(/[.,;:!?)\]]+$/, '');
        end -= raw.length - cut.length;
        raw = label = cut;
        LINK.lastIndex = end;
      }
      if (m.index > last) e.appendChild(document.createTextNode(text.slice(last, m.index)));
      e.appendChild(linkEl('span', 'inline-link', label, webUrl(raw)));
      last = end;
    }
    if (last < text.length) e.appendChild(document.createTextNode(text.slice(last)));
    return e;
  }
  function token(v, allowed, fallback) { return allowed.indexOf(v) >= 0 ? v : fallback; }
  /** @param raw the lists of the argument keep their gaps: a missing value does not move the others */
  function P(name, required, bind, raw) { return {name: name, required: !!required, bind: !!bind, raw: !!raw}; }

  // ---- charts and tables of data ----

  var SVG = 'http://www.w3.org/2000/svg';
  /** The series colors, in this order; the stylesheet sets them for the light and the dark theme. */
  var SERIES_MAX = 6;
  function svg(tag, attrs, text) {
    var e = document.createElementNS(SVG, tag);
    for (var k in attrs || {}) e.setAttribute(k, attrs[k]);
    if (text != null) e.textContent = String(text);
    return e;
  }
  function display(v) {
    if (typeof v === 'number') return isFinite(v) ? v.toLocaleString(undefined, {maximumFractionDigits: 2}) : '';
    if (v == null) return '';
    if (typeof v !== 'object') return String(v);
    // a list or a component where a text is expected: its texts, never "[object Object]"
    if (Array.isArray(v)) return v.map(display).filter(Boolean).join(', ');
    if (v.__action) return '';
    if (v.__component) {
      var q = v.props;
      return display(q.label != null ? q.label : q.text != null ? q.text : q.title != null ? q.title : q.name);
    }
    return Object.keys(v).map(function (k) { return k + ': ' + display(v[k]); }).join(', ');
  }
  /** Three significant digits, for the parameters of a fitted model. */
  function sig(v) {
    if (!isFinite(v)) return '–';
    var a = Math.abs(v);
    if (a !== 0 && (a < 0.001 || a >= 1e7)) return v.toExponential(2).replace('e', ' · 10^').replace('^+', '^');
    return Number(v.toPrecision(3)).toLocaleString(undefined, {maximumSignificantDigits: 3});
  }
  function compact(v) {
    var a = Math.abs(v);
    if (a >= 1e9) return display(v / 1e9) + ' Mrd';
    if (a >= 1e6) return display(v / 1e6) + ' M';
    if (a >= 1e4) return display(v / 1e3) + ' k';
    return display(v);
  }
  function distinct(list) {
    var out = [];
    list.forEach(function (v) { if (out.indexOf(v) < 0) out.push(v); });
    return out;
  }
  function shorten(text, max) {
    text = display(text);
    return text.length > max ? text.slice(0, Math.max(1, max - 1)) + '…' : text;
  }
  function num(v) { v = Number(v); return isFinite(v) ? v : 0; }

  /** Labels and series as the charts use them: at most SERIES_MAX series, the rest is summed up. */
  function chartData(labels, series) {
    labels = Array.isArray(labels) ? labels : [];
    var list = Array.isArray(series) ? series : [series];
    // a plain list is a single series: of numbers, or of samples (a list of numbers for every label)
    if (list.length && list.every(function (v) { return typeof v === 'number' || typeof v === 'string' || Array.isArray(v); })) {
      list = [{name: '', values: list}];
    }
    list = list.map(function (s) {
      if (s && s.__component === 'Series') return {name: display(s.props.name), values: s.props.values, errors: s.props.errors};
      if (s && typeof s === 'object' && !s.__component) return {name: display(s.name || s.label), values: s.values || s.data, errors: s.errors};
      return null;
    }).filter(function (s) { return s && Array.isArray(s.values); });
    list.forEach(function (s) {
      var given = Array.isArray(s.errors) ? s.errors : null, errors = [], any = false;
      s.values = labels.map(function (_, i) {
        var v = s.values[i];
        if (Array.isArray(v)) {
          // samples: the mean, with the standard deviation as the error
          var sample = nums(v);
          errors[i] = sd(sample);
          any = any || sample.length > 1;
          return mean(sample);
        }
        errors[i] = given ? Math.abs(num(given[i])) : 0;
        any = any || errors[i] > 0;
        return num(v);
      });
      s.errors = any ? errors : null;
    });
    if (list.length > SERIES_MAX) {
      var rest = list.slice(SERIES_MAX - 1);
      list = list.slice(0, SERIES_MAX - 1);
      list.push({name: '…', errors: null, values: labels.map(function (_, i) {
        return rest.reduce(function (a, s) { return a + s.values[i]; }, 0);
      })});
    }
    return {labels: labels.map(display), series: list};
  }
  function scale(min, max) {
    if (max <= min) max = min + 1;
    var raw = (max - min) / 4, mag = Math.pow(10, Math.floor(Math.log(raw) / Math.LN10)), n = raw / mag;
    var step = (n <= 1 ? 1 : n <= 2 ? 2 : n <= 2.5 ? 2.5 : n <= 5 ? 5 : 10) * mag;
    var lo = Math.floor(min / step) * step, hi = Math.ceil(max / step) * step, ticks = [];
    for (var t = lo; t <= hi + step / 2; t += step) ticks.push(Math.round(t / step) * step);
    return {lo: lo, hi: hi, ticks: ticks};
  }
  /** The frame of a chart: title, legend, the plot and a line that names the mark last touched. */
  function chartFrame(title, series) {
    var e = el('div', 'card chart');
    if (title) e.appendChild(el('div', 'title', title));
    if (series && series.length > 1) {
      var legend = el('div', 'legend');
      series.forEach(function (s, i) {
        var item = el('span', 'legend-item');
        item.appendChild(el('span', 'swatch s' + i));
        item.appendChild(el('span', null, s.name));
        legend.appendChild(item);
      });
      e.appendChild(legend);
    }
    var tip = el('div', 'muted small chart-tip', ' ');
    e.__tip = function (mark, text) {
      function show() { tip.textContent = text; }
      mark.addEventListener('click', show);
      mark.addEventListener('pointerenter', show);
    };
    var notes = [];
    /** A line below the plot, e.g. the equation of a fitted model. */
    e.__note = function (text, cls) {
      var note = el('div', 'chart-note');
      if (cls) note.appendChild(el('span', 'swatch ' + cls));
      note.appendChild(el('span', null, text));
      notes.push(note);
    };
    e.__finish = function (plot) {
      e.appendChild(plot);
      notes.forEach(function (n) { e.appendChild(n); });
      e.appendChild(tip);
      return e;
    };
    return e;
  }
  function tipText(label, name, value, error) {
    return label + (name ? ' · ' + name : '') + ': ' + display(value) + (error ? ' ± ' + display(error) : '');
  }

  // ---- fitted models ----

  /** Solves the linear system A·x = b, null if it has no single solution. */
  function solve(A, b) {
    var n = b.length, i, j, k;
    for (i = 0; i < n; i++) {
      var best = i;
      for (j = i + 1; j < n; j++) if (Math.abs(A[j][i]) > Math.abs(A[best][i])) best = j;
      if (Math.abs(A[best][i]) < 1e-12) return null;
      var row = A[i]; A[i] = A[best]; A[best] = row;
      var value = b[i]; b[i] = b[best]; b[best] = value;
      for (j = i + 1; j < n; j++) {
        var f = A[j][i] / A[i][i];
        for (k = i; k < n; k++) A[j][k] -= f * A[i][k];
        b[j] -= f * b[i];
      }
    }
    var x = [];
    for (i = n - 1; i >= 0; i--) {
      var sum = b[i];
      for (k = i + 1; k < n; k++) sum -= A[i][k] * x[k];
      x[i] = sum / A[i][i];
    }
    return x;
  }
  /** Least squares: the coefficients of x^0 … x^degree, null if the points do not determine them. */
  function polyfit(xs, ys, degree) {
    var n = degree + 1, mx = mean(xs), scale = sd(xs) || 1, A = [], B = [], i, j;
    if (xs.length < n) return null;
    // fitted in a centred and scaled x, which keeps the system well conditioned
    var us = xs.map(function (x) { return (x - mx) / scale; });
    for (i = 0; i < n; i++) {
      A[i] = [];
      for (j = 0; j < n; j++) A[i][j] = us.reduce(function (a, u) { return a + Math.pow(u, i + j); }, 0);
      B[i] = us.reduce(function (a, u, k) { return a + ys[k] * Math.pow(u, i); }, 0);
    }
    var c = solve(A, B);
    if (!c) return null;
    var out = [0];
    for (var d = degree; d >= 0; d--) {
      var next = out.map(function () { return 0; }).concat([0]);
      out.forEach(function (v, k) { next[k] -= v * mx / scale; next[k + 1] += v / scale; });
      next[0] += c[d];
      out = next;
    }
    return out.slice(0, n);
  }
  function signed(v) { return (v < 0 ? ' − ' : ' + ') + sig(Math.abs(v)); }
  function polynomial(degree) {
    return function (xs, ys) {
      var c = polyfit(xs, ys, degree);
      if (!c) return null;
      var powers = ['', 'x', 'x²', 'x³'], text = 'y = ' + sig(c[degree]) + powers[degree];
      for (var d = degree - 1; d >= 0; d--) text += signed(c[d]) + powers[d];
      return {text: text, f: function (x) { return c.reduce(function (a, v, k) { return a + v * Math.pow(x, k); }, 0); }};
    };
  }
  function positive(v) { return v.every(function (x) { return x > 0; }); }
  var FITS = {
    linear: polynomial(1), quadratic: polynomial(2), cubic: polynomial(3),
    exponential: function (xs, ys) {
      var c = positive(ys) && polyfit(xs, ys.map(Math.log), 1);
      if (!c) return null;
      var a = Math.exp(c[0]);
      return {text: 'y = ' + sig(a) + ' · e^(' + sig(c[1]) + 'x)', f: function (x) { return a * Math.exp(c[1] * x); }};
    },
    logarithmic: function (xs, ys) {
      var c = positive(xs) && polyfit(xs.map(Math.log), ys, 1);
      if (!c) return null;
      return {text: 'y = ' + sig(c[1]) + ' · ln x' + signed(c[0]), f: function (x) { return x > 0 ? c[0] + c[1] * Math.log(x) : NaN; }};
    },
    power: function (xs, ys) {
      var c = positive(xs) && positive(ys) && polyfit(xs.map(Math.log), ys.map(Math.log), 1);
      if (!c) return null;
      var a = Math.exp(c[0]);
      return {text: 'y = ' + sig(a) + ' · x^' + sig(c[1]), f: function (x) { return x > 0 ? a * Math.pow(x, c[1]) : NaN; }};
    }
  };
  /** The model of the kind fitted to the points with its R², null if it cannot be fitted. */
  function fitModel(kind, xs, ys) {
    if (kind === true || kind === 'trend') kind = 'linear';
    if (typeof kind !== 'string' || !FITS.hasOwnProperty(kind)) return null;
    var m = FITS[kind](xs, ys);
    if (!m) return null;
    var my = mean(ys), res = 0, tot = 0;
    ys.forEach(function (y, i) { var d = y - m.f(xs[i]); res += d * d; tot += (y - my) * (y - my); });
    m.r2 = tot ? 1 - res / tot : 1;
    m.text += ' · R² = ' + (Math.round(m.r2 * 1000) / 1000).toLocaleString(undefined, {maximumFractionDigits: 3});
    return m;
  }
  function gauss(z) { return Math.exp(-z * z / 2) / Math.sqrt(2 * Math.PI); }
  /**
   * The distribution of the kind fitted to the values: `f` is its density. Kinds: normal, lognormal
   * and kde, an estimate of the density with a Gaussian kernel.
   */
  function fitDistribution(kind, v) {
    if (kind === true) kind = 'normal';
    if (v.length < 2) return null;
    var m = mean(v), s = sd(v), n = v.length;
    if (kind === 'normal' && s > 0) {
      return {text: 'μ = ' + sig(m) + ' · σ = ' + sig(s) + ' · n = ' + n, f: function (x) { return gauss((x - m) / s) / s; }};
    }
    if (kind === 'lognormal' && positive(v)) {
      var logs = v.map(Math.log), lm = mean(logs), ls = sd(logs);
      if (!(ls > 0)) return null;
      return {text: 'ln x: μ = ' + sig(lm) + ' · σ = ' + sig(ls) + ' · n = ' + n,
        f: function (x) { return x > 0 ? gauss((Math.log(x) - lm) / ls) / (ls * x) : 0; }};
    }
    if (kind === 'kde' && s > 0) {
      // the bandwidth after Silverman
      var q = sorted(v), spread = Math.min(s, (quantile(q, .75) - quantile(q, .25)) / 1.34) || s;
      var h = 0.9 * spread * Math.pow(n, -0.2);
      return {text: 'KDE · h = ' + sig(h) + ' · n = ' + n,
        f: function (x) { return v.reduce(function (a, xi) { return a + gauss((x - xi) / h); }, 0) / (n * h); }};
    }
    return null;
  }

  var W = 320, H = 190, LEFT = 40, RIGHT = 6, TOP = 14, BOTTOM = 22;
  function axes(plot, sc, labels, band) {
    var y = function (v) { return TOP + (H - TOP - BOTTOM) * (1 - (v - sc.lo) / (sc.hi - sc.lo)); };
    sc.ticks.forEach(function (t) {
      plot.appendChild(svg('line', {x1: LEFT, x2: W - RIGHT, y1: y(t), y2: y(t), 'class': t === 0 ? 'axis' : 'grid'}));
      plot.appendChild(svg('text', {x: LEFT - 6, y: y(t) + 3.5, 'text-anchor': 'end', 'class': 'tick'}, compact(t)));
    });
    var n = labels.length, step = (W - LEFT - RIGHT) / Math.max(1, band ? n : n - 1);
    var every = Math.ceil(n / 6), max = Math.max(3, Math.floor(step * every / 6));
    labels.forEach(function (label, i) {
      if (i % every) return;
      var x = LEFT + (band ? step * (i + .5) : step * i);
      var anchor = band ? 'middle' : i === 0 ? 'start' : i === n - 1 ? 'end' : 'middle';
      plot.appendChild(svg('text', {x: x, y: H - 6, 'text-anchor': anchor, 'class': 'tick'}, shorten(label, max)));
    });
    return {y: y, step: step};
  }
  var clips = 0;
  /** Keeps what is drawn with the returned `clip-path` within the rectangle. */
  function clip(plot, x, y, w, h) {
    var id = 'openui-clip-' + (++clips), path = svg('clipPath', {id: id});
    path.appendChild(svg('rect', {x: x, y: y, width: Math.max(0, w), height: Math.max(0, h)}));
    plot.appendChild(path);
    return 'url(#' + id + ')';
  }
  /** The line of a function between two values of x; px and py map values to the plot. */
  function curve(f, lo, hi, px, py, attrs) {
    var d = '', pen = false;
    for (var i = 0; i <= 64; i++) {
      var xv = lo + (hi - lo) * i / 64, yv = f(xv);
      if (!isFinite(yv)) { pen = false; continue; }
      var y = Math.max(-1e4, Math.min(1e4, py(yv)));
      d += (pen ? 'L' : 'M') + px(xv).toFixed(1) + ',' + y.toFixed(1);
      pen = true;
    }
    attrs.d = d;
    return svg('path', attrs);
  }
  /** The standard deviation or another error of a value: a line with a cap at both ends. */
  function errorBar(plot, x, yLow, yHigh) {
    plot.appendChild(svg('path', {'class': 'error', d: 'M' + x + ',' + yLow + 'V' + yHigh +
      'M' + (x - 3) + ',' + yLow + 'H' + (x + 3) + 'M' + (x - 3) + ',' + yHigh + 'H' + (x + 3)}));
  }
  /** The lowest and highest value of the series, with their errors. */
  function extent(series, all) {
    series.forEach(function (s) {
      s.values.forEach(function (v, i) {
        var e = s.errors ? s.errors[i] : 0;
        all.push(v - e, v + e);
      });
    });
    return all;
  }
  /**
   * Fits a model to every series of a chart over labels, the labels counted from 1, and draws it.
   * `xAt(i)` is the place of the label with the index i, also between two labels.
   */
  function fitOverLabels(frame, plot, data, kind, xAt, y) {
    if (!kind || data.labels.length < 2) return;
    var area = clip(plot, LEFT, TOP, W - LEFT - RIGHT, H - TOP - BOTTOM), n = data.labels.length;
    data.series.forEach(function (s, k) {
      var m = fitModel(kind, s.values.map(function (_, i) { return i + 1; }), s.values);
      if (!m) return;
      plot.appendChild(curve(m.f, 1, n, function (v) { return xAt(v - 1); }, y, {'class': 'fit s' + k, 'clip-path': area}));
      frame.__note((s.name ? s.name + ': ' : '') + m.text, data.series.length > 1 ? 's' + k : null);
    });
  }

  /** A bar with rounded corners at the end of the data, square at the baseline. */
  function barPath(x, y0, y1, w) {
    var r = Math.min(4, w / 2, Math.abs(y1 - y0)), d = y1 < y0 ? 1 : -1;
    return 'M' + x + ',' + y0 + 'V' + (y1 + d * r) + 'Q' + x + ',' + y1 + ' ' + (x + r) + ',' + y1 +
      'H' + (x + w - r) + 'Q' + (x + w) + ',' + y1 + ' ' + (x + w) + ',' + (y1 + d * r) + 'V' + y0 + 'Z';
  }
  function barsVertical(data, title, stacked, fit) {
    var frame = chartFrame(title, data.series), plot = svg('svg', {viewBox: '0 0 ' + W + ' ' + H, 'class': 'plot'});
    var all = [0];
    data.labels.forEach(function (_, i) {
      if (stacked) all.push(data.series.reduce(function (a, s) { return a + Math.max(0, s.values[i]); }, 0));
    });
    if (!stacked) extent(data.series, all);
    var sc = scale(Math.min.apply(null, all), Math.max.apply(null, all)), ax = axes(plot, sc, data.labels, true);
    var groupW = Math.min(ax.step * .72, 56), n = data.series.length;
    data.labels.forEach(function (label, i) {
      var x0 = LEFT + ax.step * (i + .5) - groupW / 2, base = 0;
      data.series.forEach(function (s, k) {
        var v = stacked ? Math.max(0, s.values[i]) : s.values[i], w = stacked ? groupW : groupW / n, bar;
        if (stacked) {
          // a gap of the color of the card between the segments
          var top = ax.y(base + v), bottom = ax.y(base) - (base > 0 ? 2 : 0);
          bar = k === n - 1 || data.series.slice(k + 1).every(function (o) { return o.values[i] <= 0; })
            ? svg('path', {d: barPath(x0, bottom, Math.min(top, bottom), w), 'class': 's' + k})
            : svg('rect', {x: x0, y: top, width: w, height: Math.max(0, bottom - top), 'class': 's' + k});
          base += v;
        } else {
          bar = svg('path', {d: barPath(x0 + w * k + (n > 1 ? 1 : 0), ax.y(0), ax.y(v), w - (n > 1 ? 2 : 0)), 'class': 's' + k});
        }
        var error = !stacked && s.errors ? s.errors[i] : 0;
        frame.__tip(bar, tipText(label, s.name, s.values[i], error));
        plot.appendChild(bar);
        if (error) errorBar(plot, x0 + w * (k + .5), ax.y(v - error), ax.y(v + error));
      });
      // one series with few bars: the values are written on the bars
      if (n === 1 && data.labels.length <= 8 && !data.series[0].errors && !fit) {
        var v1 = data.series[0].values[i];
        plot.appendChild(svg('text', {x: LEFT + ax.step * (i + .5), y: ax.y(v1) + (v1 < 0 ? 11 : -4),
          'text-anchor': 'middle', 'class': 'tick value'}, compact(v1)));
      }
    });
    if (!stacked) fitOverLabels(frame, plot, data, fit, function (i) { return LEFT + ax.step * (i + .5); }, ax.y);
    return frame.__finish(plot);
  }
  function barsHorizontal(data, title) {
    var frame = chartFrame(title, data.series), list = el('div', 'hbars');
    var totals = data.labels.map(function (_, i) {
      return data.series.reduce(function (a, s) { return a + Math.max(0, s.values[i]); }, 0);
    });
    var max = Math.max.apply(null, totals.concat([0])) || 1;
    data.labels.forEach(function (label, i) {
      var row = el('div', 'hbar'), track = el('div', 'track');
      row.appendChild(el('div', 'name', label));
      data.series.forEach(function (s, k) {
        var seg = el('div', 'seg s' + k);
        seg.style.width = (Math.max(0, s.values[i]) / max * 100) + '%';
        frame.__tip(seg, tipText(label, s.name, s.values[i]));
        track.appendChild(seg);
      });
      row.appendChild(track);
      row.appendChild(el('div', 'value', display(totals[i])));
      list.appendChild(row);
    });
    return frame.__finish(list);
  }
  function lines(data, title, area, fit) {
    var frame = chartFrame(title, data.series), plot = svg('svg', {viewBox: '0 0 ' + W + ' ' + H, 'class': 'plot'});
    var all = extent(data.series, area ? [0] : []);
    if (!all.length) all = [0];
    var sc = scale(Math.min.apply(null, all), Math.max.apply(null, all)), ax = axes(plot, sc, data.labels, false);
    var x = function (i) { return LEFT + ax.step * i; };
    data.series.forEach(function (s, k) {
      if (!s.values.length) return;
      var d = s.values.map(function (v, i) { return (i ? 'L' : 'M') + x(i) + ',' + ax.y(v); }).join('');
      if (area) {
        var base = ax.y(Math.max(sc.lo, Math.min(0, sc.hi)));
        plot.appendChild(svg('path', {d: d + 'L' + x(s.values.length - 1) + ',' + base + 'L' + x(0) + ',' + base + 'Z', 'class': 'area s' + k}));
      }
      plot.appendChild(svg('path', {d: d, 'class': 'line s' + k}));
    });
    // the points are drawn last, each with a larger target for the finger
    data.series.forEach(function (s, k) {
      s.values.forEach(function (v, i) {
        var error = s.errors ? s.errors[i] : 0;
        if (error) errorBar(plot, x(i), ax.y(v - error), ax.y(v + error));
        if (data.labels.length <= 24) plot.appendChild(svg('circle', {cx: x(i), cy: ax.y(v), r: 3, 'class': 'dot s' + k}));
        var hit = svg('circle', {cx: x(i), cy: ax.y(v), r: 12, 'class': 'hit'});
        frame.__tip(hit, tipText(data.labels[i], s.name, v, error));
        plot.appendChild(hit);
      });
    });
    fitOverLabels(frame, plot, data, fit, x, ax.y);
    return frame.__finish(plot);
  }
  function pie(labels, values, variant, title) {
    labels = Array.isArray(labels) ? labels : [];
    var items = labels.map(function (l, i) { return {label: display(l), value: Math.max(0, num((values || [])[i]))}; })
      .filter(function (it) { return it.value > 0; });
    if (items.length > SERIES_MAX) {
      var rest = items.slice(SERIES_MAX - 1);
      items = items.slice(0, SERIES_MAX - 1);
      items.push({label: '…', value: rest.reduce(function (a, it) { return a + it.value; }, 0)});
    }
    var total = items.reduce(function (a, it) { return a + it.value; }, 0) || 1;
    var frame = chartFrame(title, null), wrap = el('div', 'pie'), plot = svg('svg', {viewBox: '-50 -50 100 100', 'class': 'pie-plot'});
    var legend = el('div', 'pie-legend'), angle = -Math.PI / 2, inner = variant === 'donut' ? 28 : 0;
    function point(r, a) { return (r * Math.cos(a)).toFixed(3) + ',' + (r * Math.sin(a)).toFixed(3); }
    items.forEach(function (it, k) {
      var sweep = it.value / total * Math.PI * 2, end = angle + Math.min(sweep, Math.PI * 2 - 1e-4), large = sweep > Math.PI ? 1 : 0;
      var d = 'M' + point(48, angle) + 'A48,48 0 ' + large + ' 1 ' + point(48, end) +
        (inner ? 'L' + point(inner, end) + 'A' + inner + ',' + inner + ' 0 ' + large + ' 0 ' + point(inner, angle) : 'L0,0') + 'Z';
      var slice = svg('path', {d: d, 'class': 'slice s' + k});
      var share = Math.round(it.value / total * 1000) / 10;
      frame.__tip(slice, it.label + ': ' + display(it.value) + ' (' + display(share) + ' %)');
      plot.appendChild(slice);
      // the legend names every slice with its value: the color alone does not say which is which
      var row = el('div', 'legend-item');
      row.appendChild(el('span', 'swatch s' + k));
      row.appendChild(el('span', 'grow', it.label));
      row.appendChild(el('span', 'value', display(share) + ' %'));
      legend.appendChild(row);
      angle += sweep;
    });
    if (inner) plot.appendChild(svg('text', {x: 0, y: 4, 'text-anchor': 'middle', 'class': 'pie-total'}, compact(total)));
    wrap.appendChild(plot);
    wrap.appendChild(legend);
    return frame.__finish(wrap);
  }
  // ---- charts over numbers: scatter plot, histogram, box plot ----

  /**
   * A plot with numbers on both axes. Returns the plot, the functions `x` and `y` that map a value
   * to it, and `area`, a clip-path for what must not leave the area between the axes.
   */
  function numericPlot(sx, sy, xLabel, yLabel, xTicks) {
    var top = TOP + (yLabel ? 14 : 0), bottom = BOTTOM + (xLabel ? 14 : 0), h = H + (xLabel ? 14 : 0) + (yLabel ? 14 : 0);
    var plot = svg('svg', {viewBox: '0 0 ' + W + ' ' + h, 'class': 'plot'});
    var x = function (v) { return LEFT + (W - LEFT - RIGHT) * (v - sx.lo) / (sx.hi - sx.lo); };
    var y = function (v) { return top + (h - top - bottom) * (1 - (v - sy.lo) / (sy.hi - sy.lo)); };
    sy.ticks.forEach(function (t) {
      plot.appendChild(svg('line', {x1: LEFT, x2: W - RIGHT, y1: y(t), y2: y(t), 'class': t === 0 && sy.lo < 0 ? 'axis' : 'grid'}));
      plot.appendChild(svg('text', {x: LEFT - 6, y: y(t) + 3.5, 'text-anchor': 'end', 'class': 'tick'}, compact(t)));
    });
    plot.appendChild(svg('line', {x1: LEFT, x2: W - RIGHT, y1: h - bottom, y2: h - bottom, 'class': 'axis'}));
    (xTicks || sx.ticks).forEach(function (t) {
      var px = x(t);
      plot.appendChild(svg('line', {x1: px, x2: px, y1: h - bottom, y2: h - bottom + 3, 'class': 'axis'}));
      plot.appendChild(svg('text', {x: px, y: h - bottom + 14, 'text-anchor': px > W - RIGHT - 12 ? 'end' : 'middle', 'class': 'tick'}, compact(t)));
    });
    if (xLabel) plot.appendChild(svg('text', {x: (LEFT + W - RIGHT) / 2, y: h - 4, 'text-anchor': 'middle', 'class': 'tick axis-title'}, shorten(xLabel, 48)));
    if (yLabel) plot.appendChild(svg('text', {x: 2, y: 10, 'class': 'tick axis-title'}, shorten(yLabel, 56)));
    return {plot: plot, x: x, y: y, area: clip(plot, LEFT, top, W - LEFT - RIGHT, h - top - bottom)};
  }

  /** The series of a scatter plot: Points(name, x, y), objects of that shape, or pairs [x, y]. */
  function scatterData(points) {
    var list = Array.isArray(points) ? points : [points];
    function isSeries(s) {
      return s && (s.__component === 'Points' || (!Array.isArray(s) && !s.__component && typeof s === 'object' && Array.isArray(s.x)));
    }
    if (list.some(isSeries)) {
      list = list.filter(isSeries).map(function (s) {
        var q = s.__component ? s.props : s, ys = Array.isArray(q.y) ? q.y : [];
        return {name: display(q.name), points: (Array.isArray(q.x) ? q.x : []).map(function (x, i) { return [x, ys[i]]; })};
      });
    } else {
      list = [{name: '', points: list.map(function (p) {
        return Array.isArray(p) ? [p[0], p[1]] : p && typeof p === 'object' ? [p.x, p.y] : null;
      })}];
    }
    list.forEach(function (s) {
      s.points = s.points.filter(function (p) {
        return p && p[0] != null && p[1] != null && p[0] !== '' && p[1] !== '' && isFinite(Number(p[0])) && isFinite(Number(p[1]));
      }).map(function (p) { return [Number(p[0]), Number(p[1])]; });
    });
    return list.filter(function (s) { return s.points.length; }).slice(0, SERIES_MAX);
  }
  function empty(frame) { return frame.__finish(el('div', 'muted', '–')); }

  function scatter(points, fit, title, xLabel, yLabel) {
    var series = scatterData(points), frame = chartFrame(title, series), xs = [], ys = [];
    series.forEach(function (s) { s.points.forEach(function (p) { xs.push(p[0]); ys.push(p[1]); }); });
    if (!xs.length) return empty(frame);
    var sx = scale(Math.min.apply(null, xs), Math.max.apply(null, xs)), sy = scale(Math.min.apply(null, ys), Math.max.apply(null, ys));
    var p = numericPlot(sx, sy, xLabel, yLabel), few = xs.length <= 80;
    // the models lie below the points
    series.forEach(function (s, k) {
      var px = s.points.map(function (q) { return q[0]; }), m = fit && fitModel(fit, px, s.points.map(function (q) { return q[1]; }));
      if (!m) return;
      p.plot.appendChild(curve(m.f, Math.min.apply(null, px), Math.max.apply(null, px), p.x, p.y, {'class': 'fit s' + k, 'clip-path': p.area}));
      frame.__note((s.name ? s.name + ': ' : '') + m.text, series.length > 1 ? 's' + k : null);
    });
    series.forEach(function (s, k) {
      s.points.forEach(function (q) {
        var dot = svg('circle', {cx: p.x(q[0]), cy: p.y(q[1]), r: few ? 4 : 2.5, 'class': 'point s' + k});
        p.plot.appendChild(dot);
        var text = (s.name ? s.name + ' · ' : '') + (xLabel ? xLabel + ' ' : 'x ') + display(q[0]) + ' · ' + (yLabel ? yLabel + ' ' : 'y ') + display(q[1]);
        if (!few) { frame.__tip(dot, text); return; }
        var hit = svg('circle', {cx: p.x(q[0]), cy: p.y(q[1]), r: 11, 'class': 'hit'});
        frame.__tip(hit, text);
        p.plot.appendChild(hit);
      });
    });
    return frame.__finish(p.plot);
  }

  function histogram(values, bins, fit, title, xLabel) {
    var v = sorted(nums(values)), frame = chartFrame(title, null), edges = [], i;
    if (!v.length) return empty(frame);
    var min = v[0], max = v[v.length - 1];
    if (Array.isArray(bins) && nums(bins).length > 1) {
      edges = sorted(nums(bins));
    } else if (Number(bins) >= 1) {
      // as many bins as asked for
      var count = Math.min(100, Math.round(Number(bins))), width = (max - min) / count || 1;
      for (i = 0; i <= count; i++) edges.push(min + width * i);
    } else {
      // the width after Freedman and Diaconis, rounded to a step that reads well
      var raw = 2 * (quantile(v, .75) - quantile(v, .25)) / Math.pow(v.length, 1 / 3);
      var wanted = raw > 0 ? (max - min) / raw : Math.log(v.length) / Math.LN2 + 1;
      wanted = Math.max(5, Math.min(30, Math.ceil(wanted)));
      var target = (max - min) / wanted || 1, mag = Math.pow(10, Math.floor(Math.log(target) / Math.LN10)), n = target / mag;
      var step = (n <= 1 ? 1 : n <= 2 ? 2 : n <= 2.5 ? 2.5 : n <= 5 ? 5 : 10) * mag, lo = Math.floor(min / step) * step;
      for (i = 0; i < 200; i++) {
        edges.push(Math.round((lo + step * i) / step) * step);
        if (i && edges[i] > max) break;
      }
    }
    var last = edges.length - 1, counts = edges.slice(0, last).map(function () { return 0; }), total = 0;
    v.forEach(function (x) {
      if (x < edges[0] || x > edges[last]) return;
      var b = last - 1;
      for (var k = 0; k < last; k++) if (x < edges[k + 1]) { b = k; break; }
      counts[b]++; total++;
    });
    var meanWidth = (edges[last] - edges[0]) / last;
    // the density of the model, scaled to the counts of the bars
    var model = fit ? fitDistribution(fit, v) : null, peak = 0;
    function expected(x) { return model.f(x) * total * meanWidth; }
    if (model) for (i = 0; i <= 64; i++) peak = Math.max(peak, expected(edges[0] + (edges[last] - edges[0]) * i / 64) || 0);
    var every = Math.ceil(edges.length / 7), ticks = edges.filter(function (_, k) { return k % every === 0; });
    var sy = scale(0, Math.max(peak, Math.max.apply(null, counts)));
    var p = numericPlot({lo: edges[0], hi: edges[last]}, sy, xLabel, null, ticks);
    counts.forEach(function (c, k) {
      var x0 = p.x(edges[k]), x1 = p.x(edges[k + 1]), gap = x1 - x0 > 4 ? 1 : 0;
      var bar = svg('path', {d: barPath(x0 + gap, p.y(0), p.y(c), x1 - x0 - 2 * gap), 'class': 's0'});
      frame.__tip(bar, display(edges[k]) + ' – ' + display(edges[k + 1]) + ': ' + display(c));
      p.plot.appendChild(bar);
    });
    if (model) {
      p.plot.appendChild(curve(expected, edges[0], edges[last], p.x, p.y, {'class': 'fit model', 'clip-path': p.area}));
      frame.__note(model.text, null);
    }
    return frame.__finish(p.plot);
  }

  /** The five numbers of a box, after Tukey: the whiskers end at the last value within 1.5 IQR. */
  function boxStats(sample) {
    if (Array.isArray(sample)) {
      var v = sorted(nums(sample));
      if (!v.length) return null;
      var q1 = quantile(v, .25), q3 = quantile(v, .75), reach = 1.5 * (q3 - q1);
      var inside = v.filter(function (x) { return x >= q1 - reach && x <= q3 + reach; });
      return {q1: q1, median: quantile(v, .5), q3: q3, lo: inside[0], hi: inside[inside.length - 1], mean: mean(v), n: v.length,
        outliers: v.filter(function (x) { return x < q1 - reach || x > q3 + reach; })};
    }
    if (!sample || typeof sample !== 'object' || sample.__component || sample.median == null) return null;
    function pick(a, b, fallback) { return sample[a] != null ? num(sample[a]) : sample[b] != null ? num(sample[b]) : fallback; }
    var median = num(sample.median), first = pick('q1', 'lower', median), third = pick('q3', 'upper', median);
    return {q1: first, median: median, q3: third, lo: pick('min', 'lo', first), hi: pick('max', 'hi', third),
      mean: sample.mean == null ? null : num(sample.mean), n: sample.n == null ? null : num(sample.n), outliers: nums(sample.outliers)};
  }
  function boxPlot(labels, samples, title, yLabel) {
    labels = (Array.isArray(labels) ? labels : [labels]).map(display);
    samples = Array.isArray(samples) ? samples : [];
    // a single sample is a list of numbers, not a list of samples
    if (labels.length === 1 && samples.length && typeof samples[0] !== 'object') samples = [samples];
    var frame = chartFrame(title, null), boxes = labels.map(function (_, i) { return boxStats(samples[i]); }), all = [];
    boxes.forEach(function (b) { if (b) all = all.concat([b.lo, b.hi], b.outliers); });
    if (!all.length) return empty(frame);
    var top = yLabel ? 14 : 0, plot = svg('svg', {viewBox: '0 ' + (-top) + ' ' + W + ' ' + (H + top), 'class': 'plot'});
    var ax = axes(plot, scale(Math.min.apply(null, all), Math.max.apply(null, all)), labels, true), w = Math.min(ax.step * .5, 44);
    if (yLabel) plot.appendChild(svg('text', {x: 2, y: 10 - top, 'class': 'tick axis-title'}, shorten(yLabel, 56)));
    boxes.forEach(function (b, i) {
      if (!b) return;
      var cx = LEFT + ax.step * (i + .5), x0 = cx - w / 2;
      plot.appendChild(svg('path', {'class': 'whisker', d: 'M' + cx + ',' + ax.y(b.hi) + 'V' + ax.y(b.q3) + 'M' + cx + ',' + ax.y(b.q1) + 'V' + ax.y(b.lo) +
        'M' + (cx - w / 4) + ',' + ax.y(b.hi) + 'H' + (cx + w / 4) + 'M' + (cx - w / 4) + ',' + ax.y(b.lo) + 'H' + (cx + w / 4)}));
      plot.appendChild(svg('rect', {x: x0, y: ax.y(b.q3), width: w, height: Math.max(1, ax.y(b.q1) - ax.y(b.q3)), rx: 3, 'class': 'box'}));
      plot.appendChild(svg('line', {x1: x0, x2: x0 + w, y1: ax.y(b.median), y2: ax.y(b.median), 'class': 'median'}));
      if (b.mean != null) plot.appendChild(svg('circle', {cx: cx, cy: ax.y(b.mean), r: 2.5, 'class': 'mean'}));
      b.outliers.forEach(function (o) { plot.appendChild(svg('circle', {cx: cx, cy: ax.y(o), r: 2.5, 'class': 'outlier'})); });
      var hit = svg('rect', {x: LEFT + ax.step * i, y: TOP, width: ax.step, height: H - TOP - BOTTOM, 'class': 'hit'});
      frame.__tip(hit, labels[i] + ': ' + display(b.lo) + ' | ' + display(b.q1) + ' | ' + display(b.median) + ' | ' + display(b.q3) + ' | ' + display(b.hi) +
        (b.mean != null ? ' · x̄ ' + display(b.mean) : '') + (b.n ? ' · n = ' + b.n : ''));
      plot.appendChild(hit);
    });
    return frame.__finish(plot);
  }

  // ---- Sankey diagram ----

  /** The flows of a Sankey diagram: Flow(source, target, value), objects of that shape, or lists. */
  function sankeyData(links) {
    var names = [], index = Object.create(null), list = [];
    function id(name) {
      name = display(name);
      if (!(name in index)) { index[name] = names.length; names.push(name); }
      return index[name];
    }
    (Array.isArray(links) ? links : []).forEach(function (l) {
      var s, t, v;
      if (Array.isArray(l)) { s = l[0]; t = l[1]; v = l[2]; }
      else if (l && l.__component === 'Flow') { s = l.props.source; t = l.props.target; v = l.props.value; }
      else if (l && typeof l === 'object' && !l.__component) {
        s = l.source != null ? l.source : l.from; t = l.target != null ? l.target : l.to; v = l.value != null ? l.value : l.amount;
      }
      v = num(v);
      if (s == null || t == null || !(v > 0) || display(s) === display(t)) return;
      list.push({s: id(s), t: id(t), v: v});
    });
    // a flow that closes a circle cannot be drawn from left to right and is left out
    var out = names.map(function () { return []; }), state = names.map(function () { return 0; });
    list.forEach(function (l) { out[l.s].push(l); });
    function visit(n) {
      state[n] = 1;
      out[n].forEach(function (l) { if (state[l.t] === 1) l.back = true; else if (!state[l.t]) visit(l.t); });
      state[n] = 2;
    }
    names.forEach(function (_, n) { if (!state[n]) visit(n); });
    return {names: names, links: list.filter(function (l) { return !l.back; })};
  }
  function sankey(links, title, unit) {
    var data = sankeyData(links), frame = chartFrame(title, null), flows = data.links;
    if (!flows.length) return empty(frame);
    var suffix = unit ? ' ' + display(unit) : '';
    var nodes = data.names.map(function (name) { return {name: name, column: 0, sum: [0, 0], from: [], to: []}; });
    // the column of a node: the longest way to it; a node where everything ends stands at the right
    for (var changed = true; changed;) {
      changed = false;
      flows.forEach(function (l) {
        if (nodes[l.t].column < nodes[l.s].column + 1) { nodes[l.t].column = nodes[l.s].column + 1; changed = true; }
      });
    }
    flows.forEach(function (l) { nodes[l.s].sum[1] += l.v; nodes[l.t].sum[0] += l.v; nodes[l.s].to.push(l); nodes[l.t].from.push(l); });
    nodes = nodes.filter(function (n) { return n.from.length || n.to.length; });
    var lastColumn = Math.max.apply(null, nodes.map(function (n) { return n.column; }));
    var columns = [];
    nodes.forEach(function (n) {
      if (!n.to.length) n.column = lastColumn;
      n.value = Math.max(n.sum[0], n.sum[1]);
      (columns[n.column] = columns[n.column] || []).push(n);
    });
    for (var c = 0; c <= lastColumn; c++) columns[c] = columns[c] || [];
    var rows = Math.max.apply(null, columns.map(function (col) { return col.length; }));
    var NODE = 10, PAD = 10, height = Math.max(150, Math.min(440, rows * 34)), unitHeight = Infinity;
    columns.forEach(function (col) {
      var sum = col.reduce(function (a, n) { return a + n.value; }, 0);
      if (sum > 0) unitHeight = Math.min(unitHeight, (height - 8 - PAD * (col.length - 1)) / sum);
    });
    function stack(col) {
      var used = col.reduce(function (a, n) { return a + n.value * unitHeight; }, 0) + PAD * (col.length - 1), y = (height - used) / 2;
      col.forEach(function (n) { n.y = y; n.h = Math.max(1, n.value * unitHeight); y += n.h + PAD; });
    }
    function centre(n) { return n.y + n.h / 2; }
    function order(col, side) {
      col.forEach(function (n, i) {
        var list = side ? n.to : n.from, weight = 0, sum = 0;
        list.forEach(function (l) { var other = nodeOf[side ? l.t : l.s]; weight += l.v; sum += l.v * centre(other); });
        n.sort = weight ? sum / weight : centre(n);
        n.rank = i;
      });
      col.sort(function (a, b) { return a.sort - b.sort || a.rank - b.rank; });
      stack(col);
    }
    var nodeOf = {};
    data.names.forEach(function (name, i) { nodeOf[i] = null; });
    nodes.forEach(function (n) { nodeOf[data.names.indexOf(n.name)] = n; });
    columns.forEach(stack);
    // nodes move towards what they are connected with, so that the bands cross less
    for (var pass = 0; pass < 4; pass++) {
      for (c = 1; c <= lastColumn; c++) order(columns[c], 0);
      for (c = lastColumn - 1; c >= 0; c--) order(columns[c], 1);
    }
    var plot = svg('svg', {viewBox: '0 0 ' + W + ' ' + height, 'class': 'plot sankey'});
    var gap = (W - NODE) / Math.max(1, lastColumn);
    // the nodes at the left have a color of their own, and so have the flows that leave them
    var colored = columns[0].length <= SERIES_MAX;
    columns[0].forEach(function (n, i) { n.cls = 's' + (colored ? i : 0); });
    nodes.forEach(function (n) {
      n.x = n.column * gap;
      n.cls = n.cls || 'neutral';
      n.to.sort(function (a, b) { return centre(nodeOf[a.t]) - centre(nodeOf[b.t]); });
      n.from.sort(function (a, b) { return centre(nodeOf[a.s]) - centre(nodeOf[b.s]); });
      var y = n.y;
      n.to.forEach(function (l) { l.y0 = y + l.v * unitHeight / 2; y += l.v * unitHeight; });
      y = n.y;
      n.from.forEach(function (l) { l.y1 = y + l.v * unitHeight / 2; y += l.v * unitHeight; });
    });
    flows.forEach(function (l) {
      var a = nodeOf[l.s], b = nodeOf[l.t], x0 = a.x + NODE, x1 = b.x, mid = (x0 + x1) / 2;
      var band = svg('path', {'class': 'flow ' + a.cls, 'stroke-width': Math.max(1, l.v * unitHeight),
        d: 'M' + x0 + ',' + l.y0 + 'C' + mid + ',' + l.y0 + ' ' + mid + ',' + l.y1 + ' ' + x1 + ',' + l.y1});
      frame.__tip(band, a.name + ' → ' + b.name + ': ' + display(l.v) + suffix);
      plot.appendChild(band);
    });
    columns.forEach(function (col, ci) {
      var lowest = -Infinity, atEnd = ci === lastColumn && lastColumn > 0;
      // the names stand beside the nodes, towards the middle of the diagram
      var room = Math.floor((ci === lastColumn - 1 || atEnd ? gap / 2 : gap) / 5.6);
      col.forEach(function (n) {
        var rect = svg('rect', {x: n.x, y: n.y, width: NODE, height: n.h, rx: Math.min(3, n.h / 2), 'class': 'node ' + n.cls});
        frame.__tip(rect, n.name + ': ' + display(n.value) + suffix);
        plot.appendChild(rect);
        var y = Math.max(8, Math.min(height - 3, centre(n) + 3.5));
        if (y - lowest < 11) return;
        var before = lowest;
        lowest = y;
        var value = compact(n.value) + suffix, x = atEnd ? n.x - 5 : n.x + NODE + 5;
        var label = svg('text', {x: x, y: y, 'text-anchor': atEnd ? 'end' : 'start', 'class': 'tick node-label'});
        if (n.name.length + value.length < room) {
          label.appendChild(svg('tspan', {'class': 'node-name'}, n.name + ' '));
          label.appendChild(svg('tspan', null, value));
        } else if (n.h >= 26 && y - 6 - before >= 11) {
          // no room beside the name: the value stands below it
          label.setAttribute('y', y - 6);
          label.appendChild(svg('tspan', {'class': 'node-name'}, shorten(n.name, room)));
          label.appendChild(svg('tspan', {x: x, dy: 12}, value));
          lowest = y + 6;
        } else {
          label.appendChild(svg('tspan', {'class': 'node-name'}, shorten(n.name, room)));
        }
        plot.appendChild(label);
      });
    });
    return frame.__finish(plot);
  }

  /** How a cell of a table is set: amounts at the right, short codes and dates in one line. */
  var AMOUNT = /^[+\-−]?\s?\d[\d.,'’\s]*\s?(%|‰|[€$£¥]|[A-Za-z]{2,5})$|^[€$£¥]\s?\d[\d.,'’\s]*$/;
  function cellClass(v) {
    if (typeof v === 'number') return 'number';
    if (v == null || typeof v === 'object') return null;
    var text = String(v).trim();
    if (text.length <= 22 && AMOUNT.test(text)) return 'number';
    if (text.length <= 24 && (!/\s/.test(text) || /^[\d\s.,:;/+\-–−]+$/.test(text))) return 'nowrap';
    return text.length > 36 ? 'long' : null;
  }
  function isComponent(v) {
    return !!v && (v.__component || (Array.isArray(v) && v.some(function (x) { return x && x.__component; })));
  }

  /** A table of data: numbers at the right, the first `headers` columns and the foot emphasized. */
  function grid(title, head, body, foot, headers, ctx) {
    var wrap = el('div', 'card table-card'), scroll = el('div', 'scroll'), table = el('table', 'table grid' + (foot ? ' pivot' : ''));
    // a column of numbers has its heading at the right as well
    var numeric = head.map(function (_, i) {
      var filled = body.filter(function (cells) { return cells[i] != null && cells[i] !== ''; });
      return filled.length > 0 && filled.every(function (cells) { return cellClass(cells[i]) === 'number'; });
    });
    if (title) wrap.appendChild(el('div', 'title table-title', title));
    function row(cells, tag, cls) {
      var tr = el('tr', cls);
      cells.forEach(function (v, i) {
        var cell;
        if (isComponent(v) && ctx) {
          // a component in a cell, e.g. a tag or a button
          cell = el(tag, 'cell-components');
          ctx.children(v).forEach(function (c) { cell.appendChild(c); });
        } else {
          cell = el(i < headers && tag === 'td' ? 'th' : tag, cls === 'head' ? null : cellClass(v), v == null ? (i && foot ? '–' : '') : display(v));
          if (v == null && i && foot) cell.className = 'number muted-cell';
          if (numeric[i] && (cls === 'head' || cellClass(v) === 'nowrap')) cell.className = 'number';
        }
        tr.appendChild(cell);
      });
      table.appendChild(tr);
    }
    row(head, 'th', 'head');
    body.forEach(function (cells) { row(cells, 'td', null); });
    if (foot) row(foot, 'td', 'foot');
    scroll.appendChild(table);
    wrap.appendChild(scroll);
    return wrap;
  }

  /**
   * The components a program may use: the order of `props` is the order of the positional
   * arguments. `render(props, ctx)` returns a DOM node; `ctx.children(list)` renders components,
   * `ctx.act(action, label)` runs an action, `ctx.get/set` read and write a bound `$variable`.
   */
  function valueEl(v, ctx) {
    if (!isComponent(v)) return el('div', 'value', v == null ? '' : display(v));
    var e = el('div', 'value cell-components');
    ctx.children(v).forEach(function (c) { e.appendChild(c); });
    return e;
  }
  var LIBRARY = {
    __root: 'Stack',
    Stack: {
      props: [P('children', true), P('direction'), P('gap')],
      render: function (p, ctx) {
        var e = el('div', 'stack ' + token(p.direction, ['row', 'column'], 'column') +
          ' gap-' + token(p.gap, ['none', 's', 'm', 'l'], 'm'));
        ctx.children(p.children).forEach(function (c) { e.appendChild(c); });
        return e;
      }
    },
    Card: {
      props: [P('children', true), P('variant')],
      render: function (p, ctx) {
        var e = el('div', 'card ' + token(p.variant, ['plain', 'highlight', 'ink', 'tint'], 'plain'));
        ctx.children(p.children).forEach(function (c) { e.appendChild(c); });
        return e;
      }
    },
    CardHeader: {
      props: [P('title', true), P('subtitle'), P('tag')],
      render: function (p, ctx) {
        var e = el('div', 'card-header'), line = el('div', 'line');
        line.appendChild(el('div', 'title', p.title));
        ctx.children([p.tag]).forEach(function (c) { line.appendChild(c); });
        e.appendChild(line);
        if (p.subtitle) e.appendChild(el('div', 'muted', p.subtitle));
        return e;
      }
    },
    Header: {
      props: [P('title', true), P('subtitle')],
      render: function (p) {
        var e = el('div', 'header');
        e.appendChild(el('h2', null, p.title));
        if (p.subtitle) e.appendChild(el('div', 'muted', p.subtitle));
        return e;
      }
    },
    TextContent: {
      props: [P('text', true), P('variant')],
      render: function (p) {
        return el('div', 'text ' + token(p.variant, ['body', 'muted', 'small', 'title', 'overline'], 'body'), p.text);
      }
    },
    Tag: {
      props: [P('text', true), P('variant')],
      render: function (p) {
        return el('span', 'tag ' + token(p.variant, ['neutral', 'primary', 'highlight'], 'neutral'), p.text);
      }
    },
    Callout: {
      props: [P('variant'), P('title', true), P('description')],
      render: function (p) {
        var e = el('div', 'callout ' + token(p.variant, ['info', 'warning', 'success'], 'info'));
        e.appendChild(el('div', 'title', p.title));
        if (p.description) e.appendChild(el('div', 'description', p.description));
        return e;
      }
    },
    Progress: {
      props: [P('value', true), P('max', true), P('label')],
      render: function (p) {
        var e = el('div', 'progress'), bar = el('div', 'bar'), fill = el('div', 'fill');
        var share = p.max > 0 ? Math.max(0, Math.min(1, p.value / p.max)) : 0;
        fill.style.width = (share * 100) + '%';
        bar.appendChild(fill); e.appendChild(bar);
        if (p.label) e.appendChild(el('div', 'muted small', p.label));
        return e;
      }
    },
    StatCard: {
      props: [P('label', true), P('value', true), P('hint')],
      render: function (p) {
        var e = el('div', 'card stat');
        e.appendChild(el('div', 'text overline', p.label));
        e.appendChild(el('div', 'value', p.value));
        if (p.hint) e.appendChild(el('div', 'muted small', p.hint));
        return e;
      }
    },
    Button: {
      props: [P('label', true), P('action'), P('variant')],
      render: function (p, ctx, self) {
        var e = el('button', 'button ' + token(p.variant, ['primary', 'secondary', 'highlight', 'ink', 'text'], 'primary'), p.label);
        e.type = 'button';
        // the id: the name of the statement, else an action given as a plain name, else the label
        var id = (self && self.__id) || (typeof p.action === 'string' && p.action) || String(p.label);
        e.addEventListener('click', function () { ctx.act(p.action, p.label, id); });
        return e;
      }
    },
    Buttons: {
      props: [P('buttons', true), P('direction')],
      render: function (p, ctx) {
        var e = el('div', 'buttons ' + token(p.direction, ['row', 'column'], 'row'));
        ctx.children(p.buttons).forEach(function (c) { e.appendChild(c); });
        return e;
      }
    },
    Link: {
      props: [P('label', true), P('url')],
      render: function (p, ctx) {
        // programs also write the address first, or only the address
        var url = webUrl(p.url), label = p.label;
        if (!url && webUrl(p.label)) { url = webUrl(p.label); label = p.url || p.label; }
        var e = linkEl('button', 'link', label, url || String(p.url));
        e.type = 'button';
        return e;
      }
    },
    Table: {
      props: [P('columns', true)],
      render: function (p, ctx) {
        var cols = (Array.isArray(p.columns) ? p.columns : []).filter(function (c) { return c && c.__component === 'Col'; });
        var rows = 0, body = [];
        cols.forEach(function (c) { if (Array.isArray(c.props.values)) rows = Math.max(rows, c.props.values.length); });
        for (var r = 0; r < rows; r++) {
          body.push(cols.map(function (c) { return Array.isArray(c.props.values) ? c.props.values[r] : null; }));
        }
        return grid(null, cols.map(function (c) { return c.props.label; }), body, null, 0, ctx);
      }
    },
    Col: {props: [P('label', true), P('values', false, false, true)], render: function () { return null; }},
    Input: {
      props: [P('label'), P('value', false, true), P('placeholder'), P('type')],
      render: function (p, ctx) {
        var e = el('label', 'field');
        if (p.label) e.appendChild(el('span', 'muted small', p.label));
        var input = el('input');
        input.type = token(p.type, ['text', 'number'], 'text');
        if (p.placeholder) input.placeholder = String(p.placeholder);
        var v = ctx.get(p.value);
        input.value = v == null ? '' : String(v);
        // the value is kept without rendering again, so that the keyboard stays open
        input.addEventListener('input', function () { ctx.set(p.value, input.value, true); });
        e.appendChild(input);
        return e;
      }
    },
    Select: {
      props: [P('label'), P('value', false, true), P('options', true)],
      render: function (p, ctx) {
        var e = el('label', 'field');
        if (p.label) e.appendChild(el('span', 'muted small', p.label));
        var select = el('select'), current = ctx.get(p.value);
        (Array.isArray(p.options) ? p.options : []).forEach(function (o) {
          var value = o && typeof o === 'object' ? o.value : o;
          var option = el('option', null, o && typeof o === 'object' ? o.label : o);
          option.value = String(value);
          if (String(value) === String(current)) option.selected = true;
          select.appendChild(option);
        });
        select.addEventListener('change', function () { ctx.set(p.value, select.value, false); });
        e.appendChild(select);
        return e;
      }
    }    ,
    Divider: {props: [], render: function () { return el('div', 'divider'); }},
    KeyValue: {
      props: [P('label', true), P('value')],
      render: function (p, ctx) {
        var e = el('div', 'key-value');
        e.appendChild(el('div', 'muted', p.label));
        e.appendChild(valueEl(p.value, ctx));
        return e;
      }
    },
    List: {
      props: [P('items', true), P('ordered')],
      render: function (p, ctx) {
        var e = el(p.ordered ? 'ol' : 'ul', 'list');
        (Array.isArray(p.items) ? p.items : [p.items]).forEach(function (item) {
          var li = el('li');
          if (item && item.__component) ctx.children([item]).forEach(function (c) { li.appendChild(c); });
          else li.appendChild(el('span', null, display(item)));
          e.appendChild(li);
        });
        return e;
      }
    },
    ListItem: {
      props: [P('title', true), P('subtitle'), P('value')],
      render: function (p, ctx) {
        var e = el('div', 'list-item'), text = el('div', 'grow');
        text.appendChild(el('div', null, p.title));
        if (p.subtitle) text.appendChild(el('div', 'muted', p.subtitle));
        e.appendChild(text);
        if (p.value != null) e.appendChild(valueEl(p.value, ctx));
        return e;
      }
    },
    Checkbox: {
      props: [P('label', true), P('value', false, true)],
      render: function (p, ctx) {
        var e = el('label', 'checkbox'), input = el('input');
        input.type = 'checkbox';
        input.checked = !!ctx.get(p.value);
        input.addEventListener('change', function () { ctx.set(p.value, input.checked, false); });
        e.appendChild(input);
        e.appendChild(el('span', null, p.label));
        return e;
      }
    },
    Accordion: {
      props: [P('title', true), P('children'), P('open')],
      render: function (p, ctx, self) {
        var key = 'accordion:' + ((self && self.__id) || p.title), e = el('details', 'card accordion');
        var open = ctx.local(key);
        e.open = open == null ? !!p.open : open;
        e.appendChild(el('summary', 'title', p.title));
        ctx.children(p.children || []).forEach(function (c) { e.appendChild(c); });
        e.addEventListener('toggle', function () { ctx.local(key, e.open); });
        return e;
      }
    },
    Tabs: {
      props: [P('tabs', true)],
      render: function (p, ctx, self) {
        var tabs = (Array.isArray(p.tabs) ? p.tabs : []).filter(function (t) { return t && t.__component === 'Tab'; });
        var key = 'tabs:' + ((self && self.__id) || tabs.map(function (t) { return t.props.label; }).join('|'));
        var e = el('div', 'tabs'), bar = el('div', 'tab-bar'), panes = [], buttons = [];
        function show(index) {
          ctx.local(key, index);
          panes.forEach(function (pane, i) { pane.style.display = i === index ? '' : 'none'; });
          buttons.forEach(function (b, i) { b.className = 'tab' + (i === index ? ' selected' : ''); });
        }
        e.appendChild(bar);
        tabs.forEach(function (t, i) {
          var b = document.createElement('button');
          b.type = 'button';
          b.textContent = String(t.props.label);
          b.addEventListener('click', function () { show(i); });
          bar.appendChild(b);
          buttons.push(b);
          var pane = el('div', 'stack column gap-m');
          ctx.children(t.props.children || []).forEach(function (c) { pane.appendChild(c); });
          e.appendChild(pane);
          panes.push(pane);
        });
        show(Math.min(ctx.local(key) || 0, Math.max(0, tabs.length - 1)));
        return e;
      }
    },
    Tab: {props: [P('label', true), P('children')], render: function () { return null; }},
    Series: {props: [P('name', true), P('values', true, false, true), P('errors')], render: function () { return null; }},
    Points: {props: [P('name', true), P('x', true, false, true), P('y', true, false, true)], render: function () { return null; }},
    Flow: {props: [P('source', true), P('target', true), P('value', true)], render: function () { return null; }},
    BarChart: {
      props: [P('labels', true), P('series', true, false, true), P('variant'), P('title'), P('fit')],
      render: function (p) {
        var variant = token(p.variant, ['grouped', 'stacked', 'horizontal'], 'grouped');
        var data = chartData(p.labels, p.series);
        return variant === 'horizontal' ? barsHorizontal(data, p.title) : barsVertical(data, p.title, variant === 'stacked', p.fit);
      }
    },
    LineChart: {
      props: [P('labels', true), P('series', true, false, true), P('variant'), P('title'), P('fit')],
      render: function (p) {
        return lines(chartData(p.labels, p.series), p.title, token(p.variant, ['line', 'area'], 'line') === 'area', p.fit);
      }
    },
    ScatterChart: {
      props: [P('points', true, false, true), P('fit'), P('title'), P('xLabel'), P('yLabel')],
      render: function (p) { return scatter(p.points, p.fit, p.title, p.xLabel, p.yLabel); }
    },
    Histogram: {
      props: [P('values', true), P('bins'), P('fit'), P('title'), P('xLabel')],
      render: function (p) { return histogram(p.values, p.bins, p.fit, p.title, p.xLabel); }
    },
    BoxPlot: {
      props: [P('labels', true), P('samples', true, false, true), P('title'), P('yLabel')],
      render: function (p) { return boxPlot(p.labels, p.samples, p.title, p.yLabel); }
    },
    Sankey: {
      props: [P('links', true), P('title'), P('unit')],
      render: function (p) { return sankey(p.links, p.title, p.unit); }
    },
    AreaChart: {
      props: [P('labels', true), P('series', true), P('title')],
      render: function (p) { return lines(chartData(p.labels, p.series), p.title, true); }
    },
    PieChart: {
      props: [P('labels', true), P('values', true), P('variant'), P('title')],
      render: function (p) { return pie(p.labels, p.values, token(p.variant, ['pie', 'donut'], 'donut'), p.title); }
    },
    DataTable: {
      props: [P('rows', true), P('columns'), P('title')],
      render: function (p, ctx) {
        var rows = (Array.isArray(p.rows) ? p.rows : []).filter(function (r) { return r && typeof r === 'object'; });
        var cols = Array.isArray(p.columns) && p.columns.length ? p.columns : distinct(rows.reduce(function (a, r) { return a.concat(Object.keys(r)); }, []));
        cols = cols.map(function (c) { return c && typeof c === 'object' ? {field: c.field, label: c.label || c.field} : {field: c, label: c}; });
        var head = cols.map(function (c) { return c.label; });
        var body = rows.map(function (r) { return cols.map(function (c) { return r[c.field]; }); });
        return grid(p.title, head, body, null, 0, ctx);
      }
    },
    PivotTable: {
      props: [P('rows', true), P('rowField', true), P('columnField'), P('valueField'), P('aggregate'), P('title')],
      render: function (p) {
        var agg = token(p.aggregate, ['sum', 'count', 'avg', 'min', 'max'], p.valueField ? 'sum' : 'count');
        var rows = (Array.isArray(p.rows) ? p.rows : []).filter(function (r) { return r && typeof r === 'object'; });
        var rowKeys = distinct(rows.map(function (r) { return r[p.rowField]; }));
        var colKeys = p.columnField ? distinct(rows.map(function (r) { return r[p.columnField]; })) : [];
        function cell(rowKey, colKey) {
          var values = [];
          rows.forEach(function (r) {
            if (rowKey !== undefined && r[p.rowField] !== rowKey) return;
            if (colKey !== undefined && r[p.columnField] !== colKey) return;
            values.push(p.valueField ? Number(r[p.valueField]) : 1);
          });
          values = values.filter(function (v) { return isFinite(v); });
          if (!values.length) return null;
          var sum = values.reduce(function (a, b) { return a + b; }, 0);
          switch (agg) {
            case 'count': return values.length;
            case 'avg': return sum / values.length;
            case 'min': return Math.min.apply(null, values);
            case 'max': return Math.max.apply(null, values);
            default: return sum;
          }
        }
        var total = 'Σ';
        var head = [String(p.rowField)].concat(colKeys.map(display), [colKeys.length ? total : (p.valueField || agg)]);
        var body = rowKeys.map(function (rk) {
          return [rk].concat(colKeys.map(function (ck) { return cell(rk, ck); }), [cell(rk, undefined)]);
        });
        var foot = [total].concat(colKeys.map(function (ck) { return cell(undefined, ck); }), [cell(undefined, undefined)]);
        return grid(p.title, head, body, foot, 1);
      }
    }
  };

  // ---- renderer ----

  /**
   * Renders a program into the container.
   *
   * @param onAction called with the list of events of an action
   * @return the errors and warnings of the program
   */
  function render(container, source, onAction) {
    var runtime = new Runtime(parse(source), LIBRARY);
    runtime.local = {};
    function draw() {
      var ctx = {
        children: function (list) {
          return (Array.isArray(list) ? list : [list]).map(node).filter(Boolean);
        },
        act: function (action, label, id) {
          var result = runtime.run(action, label);
          if (result.changed) draw();
          // a button that neither tells the host anything nor changes the screen is still a click
          if (id && !result.events.length && !result.changed) {
            result.events.push({type: 'button_clicked', params: {}, humanFriendlyMessage: label || '',
              formState: Object.assign({}, runtime.state)});
          }
          result.events.forEach(function (e) { e.id = id || ''; });
          if (result.events.length) ctx.emit(result.events);
        },
        emit: function (events) { if (onAction) onAction(events); },
        // what a component keeps while the program is drawn again, e.g. the selected tab
        local: function (key, value) {
          if (arguments.length > 1) runtime.local[key] = value;
          return runtime.local[key];
        },
        get: function (ref) { return ref && ref.__state ? runtime.state[ref.__state] : ref; },
        set: function (ref, value, quiet) {
          if (!ref || !ref.__state) return;
          runtime.state[ref.__state] = value;
          if (!quiet) draw();
        }
      };
      function node(v) {
        if (v == null || !v.__component) {
          // plain text between components is shown as text
          return typeof v === 'string' || typeof v === 'number' ? el('div', 'text body', v) : null;
        }
        try { return LIBRARY[v.__component].render(v.props, ctx, v); }
        catch (e) { runtime.error('render-error', e.message); return null; }
      }
      var root = node(runtime.root());
      container.textContent = '';
      if (root) container.appendChild(root);
    }
    // one listener for all links, also those within a text
    if (!container.__links) {
      container.__links = true;
      container.addEventListener('click', function (event) {
        for (var t = event.target; t && t !== container; t = t.parentNode) {
          if (t.__openUrl) {
            if (onAction) onAction([{type: 'open_url', params: {url: t.__openUrl},
              humanFriendlyMessage: t.textContent || '', id: ''}]);
            return;
          }
        }
      });
    }
    draw();
    return runtime.errors;
  }

  global.OpenUI = {parse: parse, render: render, library: LIBRARY, Runtime: Runtime};
})(typeof window !== 'undefined' ? window : globalThis);

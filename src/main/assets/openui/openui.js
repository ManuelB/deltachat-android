/*
 * A small interpreter for OpenUI Lang (https://www.openui.com/docs/openui-lang/specification),
 * written for the WebView of eid.chat. It has no dependencies and loads nothing from the network.
 *
 * Supported: statements `name = Expression` (the last definition wins, references may point
 * forward), the entry statement `root`, strings, numbers, booleans, null, arrays, objects,
 * references, `$variables`, member access (plucking on arrays), ternaries, the binary and unary
 * operators, component calls with positional arguments, the built-in functions (@Count, @Sum,
 * @Avg, @Min, @Max, @First, @Last, @Filter, @Sort, @Round, @Abs, @Floor, @Ceil, @Each) and the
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
  function nums(a) { return (Array.isArray(a) ? a : []).map(Number).filter(function (x) { return !isNaN(x); }); }
  var FUNCTIONS = {
    '@Count': function (a) { return Array.isArray(a) ? a.length : 0; },
    '@Sum': function (a) { return nums(a).reduce(function (x, y) { return x + y; }, 0); },
    '@Avg': function (a) { var v = nums(a); return v.length ? FUNCTIONS['@Sum'](v) / v.length : 0; },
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
        // unresolved references and invalid components are dropped from arrays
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
      var v = i < args.length ? ev(args[i]) : null;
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
    text = String(text);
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
  function P(name, required, bind) { return {name: name, required: !!required, bind: !!bind}; }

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
    return v == null ? '' : String(v);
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
    if (list.length && list.every(function (v) { return typeof v === 'number' || typeof v === 'string'; })) {
      list = [{name: '', values: list}];
    }
    list = list.map(function (s) {
      if (s && s.__component === 'Series') return {name: display(s.props.name), values: s.props.values};
      if (s && typeof s === 'object' && !s.__component) return {name: display(s.name || s.label), values: s.values || s.data};
      return null;
    }).filter(function (s) { return s && Array.isArray(s.values); });
    list.forEach(function (s) { s.values = labels.map(function (_, i) { return num(s.values[i]); }); });
    if (list.length > SERIES_MAX) {
      var rest = list.slice(SERIES_MAX - 1);
      list = list.slice(0, SERIES_MAX - 1);
      list.push({name: '…', values: labels.map(function (_, i) {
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
    e.__finish = function (plot) { e.appendChild(plot); e.appendChild(tip); return e; };
    return e;
  }
  function tipText(label, name, value) { return label + (name ? ' · ' + name : '') + ': ' + display(value); }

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
  /** A bar with rounded corners at the end of the data, square at the baseline. */
  function barPath(x, y0, y1, w) {
    var r = Math.min(4, w / 2, Math.abs(y1 - y0)), d = y1 < y0 ? 1 : -1;
    return 'M' + x + ',' + y0 + 'V' + (y1 + d * r) + 'Q' + x + ',' + y1 + ' ' + (x + r) + ',' + y1 +
      'H' + (x + w - r) + 'Q' + (x + w) + ',' + y1 + ' ' + (x + w) + ',' + (y1 + d * r) + 'V' + y0 + 'Z';
  }
  function barsVertical(data, title, stacked) {
    var frame = chartFrame(title, data.series), plot = svg('svg', {viewBox: '0 0 ' + W + ' ' + H, 'class': 'plot'});
    var all = [0];
    data.labels.forEach(function (_, i) {
      if (stacked) all.push(data.series.reduce(function (a, s) { return a + Math.max(0, s.values[i]); }, 0));
      else data.series.forEach(function (s) { all.push(s.values[i]); });
    });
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
        frame.__tip(bar, tipText(label, s.name, s.values[i]));
        plot.appendChild(bar);
      });
      // one series with few bars: the values are written on the bars
      if (n === 1 && data.labels.length <= 8) {
        var v1 = data.series[0].values[i];
        plot.appendChild(svg('text', {x: LEFT + ax.step * (i + .5), y: ax.y(v1) + (v1 < 0 ? 11 : -4),
          'text-anchor': 'middle', 'class': 'tick value'}, compact(v1)));
      }
    });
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
  function lines(data, title, area) {
    var frame = chartFrame(title, data.series), plot = svg('svg', {viewBox: '0 0 ' + W + ' ' + H, 'class': 'plot'});
    var all = area ? [0] : [];
    data.series.forEach(function (s) { all = all.concat(s.values); });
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
        if (data.labels.length <= 24) plot.appendChild(svg('circle', {cx: x(i), cy: ax.y(v), r: 3, 'class': 'dot s' + k}));
        var hit = svg('circle', {cx: x(i), cy: ax.y(v), r: 12, 'class': 'hit'});
        frame.__tip(hit, tipText(data.labels[i], s.name, v));
        plot.appendChild(hit);
      });
    });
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
  /** A table of data: numbers at the right, the first `headers` columns and the foot emphasized. */
  function grid(title, head, body, foot, headers) {
    var wrap = el('div', 'card table-card'), scroll = el('div', 'scroll'), table = el('table', 'table grid' + (foot ? ' pivot' : ''));
    // a column of numbers has its heading at the right as well
    var numeric = head.map(function (_, i) { return body.some(function (cells) { return typeof cells[i] === 'number'; }); });
    if (title) wrap.appendChild(el('div', 'title table-title', title));
    function row(cells, tag, cls) {
      var tr = el('tr', cls);
      cells.forEach(function (v, i) {
        var cell = el(i < headers && tag === 'td' ? 'th' : tag, typeof v === 'number' ? 'number' : null, v == null ? (i ? '–' : '') : display(v));
        if (v == null && i) cell.className = 'number muted-cell';
        if (cls === 'head' && numeric[i]) cell.className = 'number';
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
      render: function (p) {
        var cols = (Array.isArray(p.columns) ? p.columns : []).filter(function (c) { return c && c.__component === 'Col'; });
        var table = el('table', 'table'), head = el('tr');
        var rows = 0;
        cols.forEach(function (c) {
          head.appendChild(el('th', null, c.props.label));
          if (Array.isArray(c.props.values)) rows = Math.max(rows, c.props.values.length);
        });
        table.appendChild(head);
        for (var r = 0; r < rows; r++) {
          var tr = el('tr');
          cols.forEach(function (c) {
            var v = Array.isArray(c.props.values) ? c.props.values[r] : null;
            tr.appendChild(el('td', null, v == null ? '' : v));
          });
          table.appendChild(tr);
        }
        var wrap = el('div', 'card table-card');
        wrap.appendChild(table);
        return wrap;
      }
    },
    Col: {props: [P('label', true), P('values')], render: function () { return null; }},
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
      render: function (p) {
        var e = el('div', 'key-value');
        e.appendChild(el('div', 'muted', p.label));
        e.appendChild(el('div', 'value', p.value == null ? '' : display(p.value)));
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
      render: function (p) {
        var e = el('div', 'list-item'), text = el('div', 'grow');
        text.appendChild(el('div', null, p.title));
        if (p.subtitle) text.appendChild(el('div', 'muted', p.subtitle));
        e.appendChild(text);
        if (p.value != null) e.appendChild(el('div', 'value', display(p.value)));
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
    Series: {props: [P('name', true), P('values', true)], render: function () { return null; }},
    BarChart: {
      props: [P('labels', true), P('series', true), P('variant'), P('title')],
      render: function (p) {
        var variant = token(p.variant, ['grouped', 'stacked', 'horizontal'], 'grouped');
        var data = chartData(p.labels, p.series);
        return variant === 'horizontal' ? barsHorizontal(data, p.title) : barsVertical(data, p.title, variant === 'stacked');
      }
    },
    LineChart: {
      props: [P('labels', true), P('series', true), P('variant'), P('title')],
      render: function (p) {
        return lines(chartData(p.labels, p.series), p.title, token(p.variant, ['line', 'area'], 'line') === 'area');
      }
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
      render: function (p) {
        var rows = (Array.isArray(p.rows) ? p.rows : []).filter(function (r) { return r && typeof r === 'object'; });
        var cols = Array.isArray(p.columns) && p.columns.length ? p.columns : distinct(rows.reduce(function (a, r) { return a.concat(Object.keys(r)); }, []));
        cols = cols.map(function (c) { return c && typeof c === 'object' ? {field: c.field, label: c.label || c.field} : {field: c, label: c}; });
        var head = cols.map(function (c) { return c.label; });
        var body = rows.map(function (r) { return cols.map(function (c) { return r[c.field]; }); });
        return grid(p.title, head, body, null, 0);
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

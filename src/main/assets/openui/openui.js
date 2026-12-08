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

  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text != null) e.textContent = String(text);
    return e;
  }
  function token(v, allowed, fallback) { return allowed.indexOf(v) >= 0 ? v : fallback; }
  function P(name, required, bind) { return {name: name, required: !!required, bind: !!bind}; }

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
      props: [P('label', true), P('url', true)],
      render: function (p, ctx) {
        var e = el('button', 'link', p.label);
        e.type = 'button';
        e.addEventListener('click', function () {
          ctx.emit([{type: 'open_url', params: {url: String(p.url)}, humanFriendlyMessage: String(p.label)}]);
        });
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
    draw();
    return runtime.errors;
  }

  global.OpenUI = {parse: parse, render: render, library: LIBRARY, Runtime: Runtime};
})(typeof window !== 'undefined' ? window : globalThis);

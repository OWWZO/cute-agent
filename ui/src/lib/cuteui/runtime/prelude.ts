/**
 * 运行在 QuickJS 里的迷你 React 运行时源码。
 * 只提供同步能力：h / Fragment / useState / useReducer / useRef / useMemo / useCallback / useId / useValue
 * 以及宿主动作 toAssistant / openUrl / copy（仅记录，由宿主按手势校验后执行）。
 * 不提供 useEffect、fetch、定时器、DOM —— QuickJS 里本来也没有。
 */
export const PRELUDE_SOURCE = `(function () {
  var instances = Object.create(null);
  var shared = Object.create(null);
  var sharedDirty = Object.create(null);
  var handlers = Object.create(null);
  var actions = [];
  var collisions = [];
  var current = null;
  var idSeed = 0;
  var stateChanged = false;

  function Fragment() {}

  function pushChild(list, child) {
    if (child === null || child === undefined || child === false || child === true) return;
    if (Array.isArray(child)) {
      for (var i = 0; i < child.length; i++) pushChild(list, child[i]);
      return;
    }
    list.push(child);
  }

  function h(type, props) {
    var children = [];
    for (var i = 2; i < arguments.length; i++) pushChild(children, arguments[i]);
    return { type: type, props: props || {}, children: children };
  }

  function getInstance(path) {
    var inst = instances[path];
    if (!inst) inst = instances[path] = { hooks: [] };
    return inst;
  }

  function childPath(base, child, index) {
    if (
      child &&
      typeof child === 'object' &&
      !Array.isArray(child) &&
      child.props &&
      child.props.key !== undefined &&
      child.props.key !== null
    ) {
      return base + '.k:' + encodeURIComponent(String(child.props.key));
    }
    return base + '.' + index;
  }

  function requireCurrent(name) {
    if (!current) throw new Error(name + ' can only be called while rendering');
    return current;
  }

  function makeSetter(slot) {
    return function (next) {
      var value = typeof next === 'function' ? next(slot.value) : next;
      if (!Object.is(value, slot.value)) {
        slot.value = value;
        stateChanged = true;
      }
    };
  }

  function makeSharedSetter(entry, key) {
    return function (next) {
      var value = typeof next === 'function' ? next(entry.value) : next;
      if (!Object.is(value, entry.value)) {
        entry.value = value;
        stateChanged = true;
        sharedDirty[key] = value;
      }
    };
  }

  function useState(initial) {
    var ctx = requireCurrent('useState');
    var slot = ctx.inst.hooks[ctx.index++];
    if (!slot) {
      slot = ctx.inst.hooks[ctx.index - 1] = {
        kind: 'state',
        value: typeof initial === 'function' ? initial() : initial,
      };
    }
    return [slot.value, makeSetter(slot)];
  }

  function useReducer(reducer, initial) {
    var ctx = requireCurrent('useReducer');
    var slot = ctx.inst.hooks[ctx.index++];
    if (!slot) {
      slot = ctx.inst.hooks[ctx.index - 1] = { kind: 'reducer', value: initial };
    }
    slot.reducer = reducer;
    return [
      slot.value,
      function (action) {
        var next = slot.reducer(slot.value, action);
        if (!Object.is(next, slot.value)) {
          slot.value = next;
          stateChanged = true;
        }
      },
    ];
  }

  function useRef(initial) {
    var ctx = requireCurrent('useRef');
    var slot = ctx.inst.hooks[ctx.index++];
    if (!slot) {
      slot = ctx.inst.hooks[ctx.index - 1] = { kind: 'ref', value: { current: initial } };
    }
    return slot.value;
  }

  function sameDeps(a, b) {
    if (!a || !b || a.length !== b.length) return false;
    for (var i = 0; i < a.length; i++) {
      if (!Object.is(a[i], b[i])) return false;
    }
    return true;
  }

  function useMemo(factory, deps) {
    var ctx = requireCurrent('useMemo');
    var slot = ctx.inst.hooks[ctx.index++];
    if (!slot) {
      slot = ctx.inst.hooks[ctx.index - 1] = { kind: 'memo', deps: undefined, value: undefined };
    }
    if (!sameDeps(slot.deps, deps)) {
      slot.value = factory();
      slot.deps = deps;
    }
    return slot.value;
  }

  function useCallback(fn, deps) {
    return useMemo(function () {
      return fn;
    }, deps);
  }

  function useId() {
    var ctx = requireCurrent('useId');
    var slot = ctx.inst.hooks[ctx.index++];
    if (!slot) {
      slot = ctx.inst.hooks[ctx.index - 1] = { kind: 'id', value: 'c' + ++idSeed };
    }
    return slot.value;
  }

  function useValue(key, initial) {
    var ctx = requireCurrent('useValue');
    var slot = ctx.inst.hooks[ctx.index++];
    var entry = shared[key];
    if (!slot) {
      slot = ctx.inst.hooks[ctx.index - 1] = { kind: 'value', key: key };
      if (!entry) {
        entry = shared[key] = { value: typeof initial === 'function' ? initial() : initial };
      } else if (
        !entry.synced &&
        initial !== undefined &&
        JSON.stringify(entry.value) !== JSON.stringify(initial)
      ) {
        collisions.push(key);
      }
    } else if (!entry) {
      entry = shared[key] = { value: typeof initial === 'function' ? initial() : initial };
    }
    return [entry.value, makeSharedSetter(entry, key)];
  }

  function applyShared(updates) {
    for (var i = 0; i < updates.length; i++) {
      var u = updates[i];
      var entry = shared[u.key];
      if (!entry) shared[u.key] = { value: u.value, synced: true };
      else {
        entry.value = u.value;
        entry.synced = true;
      }
    }
    return true;
  }

  function toAssistant(payload) {
    actions.push({ action: 'toAssistant', payload: payload });
  }
  function openUrl(url) {
    actions.push({ action: 'openUrl', payload: url });
  }
  function copy(text) {
    actions.push({ action: 'copy', payload: text });
  }

  function toJson(value) {
    if (value === null) return null;
    var t = typeof value;
    if (t === 'string' || t === 'boolean') return value;
    if (t === 'number') return isFinite(value) ? value : null;
    if (Array.isArray(value)) {
      var arr = [];
      for (var i = 0; i < value.length; i++) {
        var item = toJson(value[i]);
        if (item !== undefined) arr.push(item);
      }
      return arr;
    }
    if (t === 'object') {
      var out = {};
      for (var k in value) {
        if (!Object.prototype.hasOwnProperty.call(value, k)) continue;
        var v = toJson(value[k]);
        if (v !== undefined) out[k] = v;
      }
      return out;
    }
    return undefined;
  }

  function serialize(node, path, depth) {
    if (depth > 60) throw new Error('视图树过深');
    if (node === null || node === undefined || node === false || node === true) return null;
    if (typeof node === 'string' || typeof node === 'number') return String(node);
    if (Array.isArray(node)) {
      var list = [];
      for (var i = 0; i < node.length; i++) {
        var item = serialize(node[i], childPath(path, node[i], i), depth);
        if (item === null) continue;
        if (Array.isArray(item)) list = list.concat(item);
        else list.push(item);
      }
      return list;
    }
    if (typeof node.type === 'function') {
      var inst = getInstance(path);
      var prev = current;
      current = { inst: inst, index: 0 };
      var rendered;
      try {
        rendered = node.type(node.props);
      } finally {
        current = prev;
      }
      return serialize(rendered, path + '.r', depth + 1);
    }
    var props = {};
    var handlersOut = {};
    var key;
    for (var name in node.props) {
      if (!Object.prototype.hasOwnProperty.call(node.props, name)) continue;
      var val = node.props[name];
      if (name === 'children') continue;
      if (typeof val === 'function') {
        var hid = 'h:' + path + ':' + name;
        handlers[hid] = val;
        handlersOut[name] = hid;
      } else if (name === 'key') {
        key = String(val);
      } else if (val !== undefined) {
        var json = toJson(val);
        if (json !== undefined) props[name] = json;
      }
    }
    var children = [];
    for (var c = 0; c < node.children.length; c++) {
      var child = serialize(
        node.children[c],
        childPath(path, node.children[c], c),
        depth + 1
      );
      if (child === null) continue;
      if (Array.isArray(child)) children = children.concat(child);
      else children.push(child);
    }
    var out = { tag: String(node.type), props: props, children: children };
    if (Object.keys(handlersOut).length > 0) out.handlers = handlersOut;
    if (key !== undefined) out.key = key;
    return out;
  }

  function render() {
    stateChanged = false;
    handlers = Object.create(null);
    var root = serialize({ type: Block, props: {}, children: [] }, 'root', 0);
    var warnings = collisions.slice();
    collisions.length = 0;
    var changed = sharedDirty;
    sharedDirty = Object.create(null);
    var sharedValues = {};
    for (var key in shared) sharedValues[key] = shared[key].value;
    return JSON.stringify({
      view: root,
      collisions: warnings,
      shared: changed,
      sharedValues: sharedValues
    });
  }

  function dispatch(handlerId, event) {
    var fn = handlers[handlerId];
    if (typeof fn !== 'function') throw new Error('找不到事件处理函数');
    fn(event);
    return JSON.stringify({ ok: true });
  }

  function snapshot() {
    var state = {};
    for (var path in instances) {
      var hooks = instances[path].hooks;
      var saved = [];
      for (var i = 0; i < hooks.length; i++) {
        var s = hooks[i];
        if (!s) {
          saved.push(null);
          continue;
        }
        if (s.kind === 'state' || s.kind === 'reducer') {
          saved.push({ kind: s.kind, value: toJson(s.value) });
        } else if (s.kind === 'value') {
          saved.push({ kind: 'value', key: s.key });
        } else {
          saved.push(null);
        }
      }
      state[path] = saved;
    }
    var sharedOut = {};
    for (var key in shared) sharedOut[key] = toJson(shared[key].value);
    return JSON.stringify({ state: state, shared: sharedOut });
  }

  function restore(json) {
    var data = JSON.parse(json);
    instances = Object.create(null);
    shared = Object.create(null);
    var paths = data.state || {};
    for (var path in paths) {
      var hooks = [];
      var saved = paths[path];
      for (var i = 0; i < saved.length; i++) {
        var s = saved[i];
        hooks.push(s ? { kind: s.kind, key: s.key, value: s.value } : undefined);
      }
      instances[path] = { hooks: hooks };
    }
    var sharedIn = data.shared || {};
    for (var key in sharedIn) shared[key] = { value: sharedIn[key] };
    return true;
  }

  function drainActions() {
    var out = actions.slice();
    actions.length = 0;
    return JSON.stringify(out);
  }

  globalThis.h = h;
  globalThis.Fragment = Fragment;
  globalThis.useState = useState;
  globalThis.useReducer = useReducer;
  globalThis.useRef = useRef;
  globalThis.useMemo = useMemo;
  globalThis.useCallback = useCallback;
  globalThis.useId = useId;
  globalThis.useValue = useValue;
  globalThis.toAssistant = toAssistant;
  globalThis.openUrl = openUrl;
  globalThis.copy = copy;
  globalThis.__cute = {
    render: render,
    dispatch: dispatch,
    snapshot: snapshot,
    restore: restore,
    applyShared: applyShared,
    drainActions: drainActions,
  };

  // 沙箱里本来没有 fetch / 定时器 / DOM；再显式禁掉动态执行入口
  try {
    globalThis.eval = undefined;
  } catch (e) {}
  try {
    globalThis.Function = undefined;
  } catch (e) {}
})();`;

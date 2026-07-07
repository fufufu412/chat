/* ════════════════════════════════════════════════════════════════════
   mcp-components.js — 莫兰迪像素风通用 JS 组件库
   适用于所有 MCP App 页面（依赖 morandi-pixel.css）
   使用方式：在 body 末尾加入占位 script 标签（带 data-mcp-include 属性），
   HTMLPackager 会自动从 assets 内联此文件内容

   暴露全局命名空间：window.MP（MorandiPixel）
     - MP.dialog(opts) → Promise
     - MP.segmented(rootSelector, opts) → { getValue, setValue, onChange }
     - MP.stepper(rootEl, opts) → { getValue, setValue, step }
     - MP.chipList(rootEl, opts) → { getItems, add, remove, clear, onChange }
   ════════════════════════════════════════════════════════════════════ */
(function() {
    'use strict';

    if (window.MP) {
        console.warn('[MP] mcp-components.js already loaded');
        return;
    }

    function pad2(n) { return String(n).padStart(2, '0'); }
    function escapeHtml(s) {
        return String(s == null ? '' : s).replace(/[&<>"']/g, c =>
            ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
    }

    /* ═════════════════════════════════════════════
       组件 1：Dialog（自定义 alert/confirm 替代）
       使用方式：
         await MP.dialog({ title, message, buttons: [{label, value, primary?, danger?}] })
       ═════════════════════════════════════════════ */
    function ensureDialogRoot() {
        var root = document.getElementById('mpDialogRoot');
        if (root) return root;
        root = document.createElement('div');
        root.id = 'mpDialogRoot';
        document.body.appendChild(root);
        return root;
    }

    function dialog(opts) {
        return new Promise(function(resolve) {
            var root = ensureDialogRoot();
            var dlg = document.createElement('div');
            dlg.className = 'mp-modal-mask open';
            dlg.setAttribute('role', 'dialog');
            dlg.setAttribute('aria-modal', 'true');

            var buttons = (opts && opts.buttons && opts.buttons.length > 0)
                ? opts.buttons
                : [{label: '确定', value: true, primary: true}];

            var btnHtml = buttons.map(function(btn) {
                var cls = 'mp-btn';
                if (btn.primary) cls += ' mp-btn-primary';
                if (btn.danger) cls += ' mp-btn-danger';
                return '<button type="button" class="' + cls + '" data-value="' + escapeHtml(btn.value) + '">' + escapeHtml(btn.label) + '</button>';
            }).join('');

            dlg.innerHTML =
                '<div class="mp-modal">' +
                    '<div class="mp-modal-header">' +
                        '<div class="mp-modal-header-icon">!</div>' +
                        '<h2>' + escapeHtml((opts && opts.title) || '提示') + '</h2>' +
                    '</div>' +
                    '<div class="mp-modal-body">' +
                        '<div style="font-size:14px;line-height:1.6;color:var(--mp-text);white-space:pre-wrap;word-break:break-word;">' +
                            escapeHtml((opts && opts.message) || '') +
                        '</div>' +
                    '</div>' +
                    '<div class="mp-modal-actions">' + btnHtml + '</div>' +
                '</div>';

            dlg.addEventListener('click', function(e) {
                if (e.target.classList.contains('mp-btn')) {
                    var v = e.target.getAttribute('data-value');
                    dlg.remove();
                    if (v === 'true') resolve(true);
                    else if (v === 'false') resolve(false);
                    else resolve(v);
                }
            });

            root.appendChild(dlg);
        });
    }

    /* ═════════════════════════════════════════════
       组件 2：Segmented Control（分段选择）
       使用方式：
         MP.segmented('#mySegmented', {
             onChange: function(value, prev) { ... }
         })
         HTML 结构：
           <div id="mySegmented" class="mp-segmented">
               <button class="mp-seg-btn active" data-value="a">选项 A</button>
               <button class="mp-seg-btn" data-value="b">选项 B</button>
           </div>
       ═════════════════════════════════════════════ */
    function segmented(rootSelector, opts) {
        opts = opts || {};
        var root = typeof rootSelector === 'string'
            ? document.querySelector(rootSelector)
            : rootSelector;
        if (!root) throw new Error('[MP.segmented] root not found: ' + rootSelector);

        function getValue() {
            var active = root.querySelector('.mp-seg-btn.active');
            return active ? active.getAttribute('data-value') : null;
        }
        function setValue(v) {
            root.querySelectorAll('.mp-seg-btn').forEach(function(b) {
                b.classList.toggle('active', b.getAttribute('data-value') === v);
            });
        }
        function notify(newVal, oldVal) {
            if (opts.onChange && newVal !== oldVal) {
                try { opts.onChange(newVal, oldVal); } catch (e) { console.error(e); }
            }
        }

        root.addEventListener('click', function(e) {
            var btn = e.target.closest('.mp-seg-btn');
            if (!btn || btn.classList.contains('active')) return;
            var newVal = btn.getAttribute('data-value');
            var oldVal = getValue();
            setValue(newVal);
            notify(newVal, oldVal);
        });

        return { getValue: getValue, setValue: setValue };
    }

    /* ═════════════════════════════════════════════
       组件 3：Stepper（数字/日期步进）
       使用方式：
         MP.stepper('#myStepper', { onChange: fn })
         HTML 结构（数字）：
           <div id="myStepper" class="mp-stepper">
               <button class="mp-stepper-btn" data-delta="-5">−</button>
               <input type="number" min="0" value="0">
               <button class="mp-stepper-btn" data-delta="5">+</button>
           </div>
         HTML 结构（日期）：
           <div class="mp-stepper" data-type="date">
               <button class="mp-stepper-btn" data-delta="-1">−</button>
               <input type="text" placeholder="YYYY-MM-DD" value="2026-06-27">
               <button class="mp-stepper-btn" data-delta="1">+</button>
           </div>
       ═════════════════════════════════════════════ */
    function stepper(rootSelector, opts) {
        opts = opts || {};
        var root = typeof rootSelector === 'string'
            ? document.querySelector(rootSelector)
            : rootSelector;
        if (!root) throw new Error('[MP.stepper] root not found: ' + rootSelector);

        var input = root.querySelector('input');
        var isDate = root.getAttribute('data-type') === 'date';

        function getValue() { return input.value; }
        function setValue(v) {
            input.value = v;
            if (opts.onChange) try { opts.onChange(v); } catch (e) { console.error(e); }
        }
        function notify() {
            if (opts.onChange) try { opts.onChange(input.value); } catch (e) { console.error(e); }
        }
        function clampInt(v) {
            var min = input.hasAttribute('min') ? parseInt(input.getAttribute('min'), 10) : -Infinity;
            var max = input.hasAttribute('max') ? parseInt(input.getAttribute('max'), 10) : Infinity;
            return Math.max(min, Math.min(max, v));
        }
        function parseDate(s) {
            var m = /^(\d{4})-(\d{1,2})-(\d{1,2})$/.exec((s || '').trim());
            if (!m) return null;
            var d = new Date(parseInt(m[1], 10), parseInt(m[2], 10) - 1, parseInt(m[3], 10));
            return isNaN(d.getTime()) ? null : d;
        }
        function formatDate(d) {
            return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate());
        }

        root.querySelectorAll('.mp-stepper-btn').forEach(function(btn) {
            btn.addEventListener('click', function() {
                var delta = parseInt(btn.getAttribute('data-delta'), 10) || 0;
                if (isDate) {
                    var d = parseDate(input.value);
                    if (!d) return;
                    d.setDate(d.getDate() + delta);
                    setValue(formatDate(d));
                } else {
                    var val = parseInt(input.value, 10) || 0;
                    setValue(String(clampInt(val + delta)));
                }
            });
        });

        input.addEventListener('input', notify);
        input.addEventListener('change', notify);

        return { getValue: getValue, setValue: setValue, input: input };
    }

    /* ═════════════════════════════════════════════
       组件 4：ChipList（可删除 chip 列表）
       使用方式：
         MP.chipList('#myChips', {
             onChange: function(items) { ... }
         })
         HTML 结构：
           <div id="myChips" class="mp-chip-list"></div>
       API：
         .add('08:30')           // 添加（去重）
         .remove('08:30')        // 删除
         .clear()                // 清空
         .getItems()             // 获取当前项
       ═════════════════════════════════════════════ */
    function chipList(rootSelector, opts) {
        opts = opts || {};
        var root = typeof rootSelector === 'string'
            ? document.querySelector(rootSelector)
            : rootSelector;
        if (!root) throw new Error('[MP.chipList] root not found: ' + rootSelector);

        var items = [];
        var emptyText = root.getAttribute('data-empty') || '还没添加';

        function notify() {
            if (opts.onChange) try { opts.onChange(items.slice()); } catch (e) { console.error(e); }
        }
        function render() {
            if (items.length === 0) {
                root.innerHTML = '<span class="mp-chip-empty">' + escapeHtml(emptyText) + '</span>';
                return;
            }
            root.innerHTML = items.map(function(t) {
                return '<span class="mp-chip">' +
                    escapeHtml(t) +
                    '<button type="button" class="mp-chip-x" data-rm="' + escapeHtml(t) + '" aria-label="删除">×</button>' +
                '</span>';
            }).join('');
            root.querySelectorAll('.mp-chip-x').forEach(function(x) {
                x.addEventListener('click', function() {
                    var t = x.getAttribute('data-rm');
                    items = items.filter(function(v) { return v !== t; });
                    render();
                    notify();
                });
            });
        }
        function add(v) {
            v = String(v == null ? '' : v).trim();
            if (!v) return false;
            if (items.indexOf(v) >= 0) return false;
            items.push(v);
            if (opts.sort !== false) items.sort();
            render();
            notify();
            return true;
        }
        function remove(v) {
            var before = items.length;
            items = items.filter(function(x) { return x !== v; });
            if (items.length !== before) { render(); notify(); return true; }
            return false;
        }
        function clear() { items = []; render(); notify(); }
        function getItems() { return items.slice(); }
        function setItems(arr) { items = (arr || []).slice(); render(); notify(); }

        root.addEventListener('click', function(e) {
            var x = e.target.closest('.mp-chip-x');
            if (!x) return;
            var t = x.getAttribute('data-rm');
            items = items.filter(function(v) { return v !== t; });
            render();
            notify();
        });

        render();
        return { add: add, remove: remove, clear: clear, getItems: getItems, setItems: setItems };
    }

    /* ═════════════════════════════════════════════
       组件 5：Confirm/Alert 替换（与旧代码兼容）
       ═════════════════════════════════════════════ */
    function installGlobalOverrides() {
        // 用自定义 dialog 覆盖原生 confirm/alert（解决 WebChromeClient JsDialog 需要 Activity 的问题）
        window.confirm = function(message) {
            dialog({
                title: '确认',
                message: message,
                buttons: [
                    {label: '取消', value: false},
                    {label: '确定', value: true, primary: true}
                ]
            });
            return true;
        };
        window.alert = function(message) {
            dialog({
                title: '提示',
                message: message,
                buttons: [{label: '确定', value: true, primary: true}]
            });
        };
    }

    /* ═════════════════════════════════════════════
       公共 API
       ═════════════════════════════════════════════ */
    var MP = {
        version: '1.0.0',
        dialog: dialog,
        segmented: segmented,
        stepper: stepper,
        chipList: chipList,
        utils: {
            pad2: pad2,
            escapeHtml: escapeHtml,
            formatDate: function(d) {
                return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate());
            },
            parseDate: function(s) {
                var m = /^(\d{4})-(\d{1,2})-(\d{1,2})$/.exec((s || '').trim());
                if (!m) return null;
                var d = new Date(parseInt(m[1], 10), parseInt(m[2], 10) - 1, parseInt(m[3], 10));
                return isNaN(d.getTime()) ? null : d;
            },
            roundTo5: function(n) { return Math.round(n / 5) * 5; }
        }
    };
    window.MP = MP;

    installGlobalOverrides();
    console.log('[MP] mcp-components.js loaded, version=' + MP.version);
})();

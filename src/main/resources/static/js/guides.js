(() => {
    const page = document.getElementById('guide-page');
    if (!page) return;

    /* ---- state ---- */
    const apiUrl = page.dataset.api;
    const imageBase = page.dataset.images;
    const isAdmin = page.dataset.admin === 'true';
    const csrfHeader = page.dataset.header || 'X-CSRF-TOKEN';
    const csrf = { [csrfHeader]: page.dataset.csrf || '' };

    const nodes = [];
    let version = 0;
    let selectedId = null;
    let editing = false;
    let dirty = false;
    let uploading = false;
    let saving = false;
    let pendingAfterBlock = null;   // block object to insert image after
    let pendingImageNodeId = null;

    /* ---- DOM refs ---- */
    const tree = document.getElementById('guide-tree');
    const title = document.getElementById('guide-title');
    const contentArea = document.getElementById('guide-content');
    const editorArea = document.getElementById('guide-editor');
    const blocksContainer = document.getElementById('guide-blocks');
    const statusEl = document.getElementById('guide-status');
    const toolbar = document.getElementById('guide-toolbar');
    const editToggle = document.getElementById('guide-edit-toggle');
    const nameInput = document.getElementById('guide-name');
    const uploadInput = document.getElementById('guide-upload');
    const sidebarAdmin = document.getElementById('guide-sidebar-admin');
    const sidebarNodeActions = document.querySelector('.guide-sidebar-node-actions');

    /* ---- util ---- */
    const request = async (url, options = {}) => {
        const response = await fetch(url, { credentials: 'same-origin', ...options });
        if (!response.ok) {
            if (response.status === 409) throw new Error('内容已被其他管理员更新，请刷新页面后重试。');
            const body = await response.json().catch(() => ({}));
            throw new Error(body.message || `请求失败（${response.status}）`);
        }
        return response.status === 204 ? null : response.json();
    };
    const showStatus = (msg, error = false) => {
        statusEl.textContent = msg;
        statusEl.hidden = !msg;
        statusEl.classList.toggle('is-error', error);
    };
    const selectedNode = () => nodes.find(n => n.id === selectedId) || null;
    const randomId = () => {
        if (typeof crypto.randomUUID === 'function') return crypto.randomUUID();
        const bytes = crypto.getRandomValues(new Uint8Array(16));
        bytes[6] = (bytes[6] & 15) | 64; bytes[8] = (bytes[8] & 63) | 128;
        const hex = Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('');
        return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
    };
    const boldClass = (block) => {
        const set = new Set();
        (block.boldRanges || []).forEach(([s, e]) => { for (let i = s; i < e; i++) set.add(i); });
        return (i) => set.has(i) ? 'bold' : '';
    };

    window.addEventListener('beforeunload', e => {
        if (!editing || !dirty) return;
        e.preventDefault(); e.returnValue = '';
    });

    /* ---- Tree ---- */
    function renderTree() {
        tree.replaceChildren();
        const list = document.createElement('ul');
        list.className = 'guide-tree-list';
        nodes.filter(n => !n.parentId).forEach(root => {
            const item = document.createElement('li');
            const btn = document.createElement('button');
            btn.type = 'button';
            btn.className = 'guide-tree-button';
            btn.textContent = root.title;
            btn.setAttribute('aria-current', root.id === selectedId ? 'page' : 'false');
            btn.addEventListener('click', () => selectNode(root.id));
            item.append(btn);
            const children = nodes.filter(n => n.parentId === root.id);
            if (children.length) {
                const childList = document.createElement('ul');
                childList.className = 'guide-tree-children';
                children.forEach(ch => {
                    const li = document.createElement('li');
                    const cb = document.createElement('button');
                    cb.type = 'button';
                    cb.className = 'guide-tree-button';
                    cb.textContent = ch.title;
                    cb.setAttribute('aria-current', ch.id === selectedId ? 'page' : 'false');
                    cb.addEventListener('click', () => selectNode(ch.id));
                    li.append(cb);
                    childList.append(li);
                });
                item.append(childList);
            }
            list.append(item);
        });
        tree.append(list);
        if (isAdmin && !nodes.length) {
            const p = document.createElement('p');
            p.className = 'guide-empty';
            p.textContent = '还没有攻略目录，请新增一级目录。';
            tree.append(p);
        }
        refreshSidebarAdmin();
    }

    function refreshSidebarAdmin() {
        if (!isAdmin) return;
        const node = selectedNode();
        sidebarNodeActions.hidden = !node;
        document.getElementById('guide-add-child').disabled = !selectedId || !!(node && node.parentId);
        if (node) nameInput.value = node.title;
    }

    /* ---- Content rendering (reading mode) ---- */
    function renderContent(node) {
        contentArea.replaceChildren();
        if (!node) {
            title.textContent = '攻略专区';
            const p = document.createElement('p');
            p.className = 'guide-empty';
            p.textContent = isAdmin ? '从左侧选择目录开始编写攻略。' : '攻略内容正在整理中，敬请期待。';
            contentArea.append(p);
            return;
        }
        title.textContent = node.title;
        if (!node.blocks.length) {
            const p = document.createElement('p');
            p.className = 'guide-empty';
            p.textContent = isAdmin ? '点击"编辑"按钮添加攻略内容。' : '该攻略暂时没有正文。';
            contentArea.append(p);
            return;
        }
        node.blocks.forEach(block => contentArea.append(renderBlockRead(block)));
    }

    function renderBlockRead(block) {
        if (block.type === 'image') return renderImageRead(block);
        if (block.type === 'code') return renderCodeRead(block);
        return renderTextRead(block);
    }

    function renderImageRead(block) {
        const fig = document.createElement('figure');
        fig.className = 'guide-content-figure';
        const img = document.createElement('img');
        img.src = imageBase + encodeURIComponent(block.imageId);
        img.alt = block.alt || '';
        img.style.width = `${Math.min(100, Math.max(15, Number(block.width) || 100))}%`;
        img.loading = 'lazy';
        fig.append(img);
        if (block.caption) {
            const cap = document.createElement('figcaption');
            cap.textContent = block.caption;
            fig.append(cap);
        }
        return fig;
    }

    function renderCodeRead(block) {
        const wrap = document.createElement('div');
        wrap.className = 'guide-content-code';
        const hdr = document.createElement('div');
        hdr.className = 'guide-content-code-header';
        hdr.innerHTML = `<span>${escapeHtml(block.language || 'code')}</span>`;
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'guide-bt-btn';
        btn.textContent = '复制';
        btn.addEventListener('click', () => {
            navigator.clipboard.writeText(block.text).then(() => { btn.textContent = '已复制'; setTimeout(() => { btn.textContent = '复制'; }, 1500); });
        });
        hdr.append(btn);
        wrap.append(hdr);
        const pre = document.createElement('pre');
        pre.textContent = block.text || '';
        wrap.append(pre);
        return wrap;
    }

    function renderTextRead(block) {
        const el = block.type === 'heading' ? document.createElement('h2')
            : block.type === 'note' ? document.createElement('div') : document.createElement('p');
        if (block.type === 'heading') el.className = 'guide-content-heading';
        else if (block.type === 'note') el.className = 'guide-content-note';
        else el.className = 'guide-content-para';

        const fs = block.fontSize || 'normal';
        if (fs !== 'normal') el.classList.add('fs-' + fs);

        if (block.boldRanges && block.boldRanges.length) {
            renderBoldText(el, block.text || '', block.boldRanges);
        } else {
            el.textContent = block.text || '';
        }
        return el;
    }

    function renderBoldText(parent, text, ranges) {
        // Merge overlapping ranges
        const merged = [];
        const sorted = [...ranges].sort((a, b) => a[0] - b[0]);
        for (const [s, e] of sorted) {
            if (merged.length && merged[merged.length - 1][1] >= s) {
                merged[merged.length - 1][1] = Math.max(merged[merged.length - 1][1], e);
            } else {
                merged.push([s, e]);
            }
        }
        let pos = 0;
        for (const [s, e] of merged) {
            if (s > pos) parent.append(document.createTextNode(text.slice(pos, s)));
            const strong = document.createElement('strong');
            strong.textContent = text.slice(s, e);
            parent.append(strong);
            pos = e;
        }
        if (pos < text.length) parent.append(document.createTextNode(text.slice(pos)));
    }

    function escapeHtml(str) {
        const map = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' };
        return str.replace(/[&<>"]/g, c => map[c]);
    }

    /* ---- Edit mode ---- */
    function enterEditMode() {
        editing = true;
        editToggle.classList.add('is-editing');
        editToggle.querySelector('span').textContent = '退出编辑';
        toolbar.hidden = false;
        contentArea.hidden = true;
        editorArea.hidden = false;
        renderEditor();
    }

    function exitEditMode(silent = false) {
        if (dirty && !silent) {
            if (!window.confirm('有未保存的修改，确定退出编辑吗？')) return;
        }
        editing = false; dirty = false;
        editToggle.classList.remove('is-editing');
        editToggle.querySelector('span').textContent = '编辑';
        toolbar.hidden = true;
        contentArea.hidden = false;
        editorArea.hidden = true;
        showStatus('');
        renderContent(selectedNode());
    }

    function renderEditor() {
        if (!editing) return;
        const node = selectedNode();
        blocksContainer.replaceChildren();
        if (!node) { blocksContainer.innerHTML = '<p class="guide-empty">请先选择或新增一个目录。</p>'; return; }
        if (!node.blocks.length) {
            const insert = createInsertBetween(null);
            blocksContainer.append(insert);
        }
        node.blocks.forEach((block, idx) => {
            blocksContainer.append(createBlockCard(block, idx));
            const insert = createInsertBetween(block);
            blocksContainer.append(insert);
        });
    }

    function createInsertBetween(afterBlock) {
        const wrap = document.createElement('div');
        wrap.className = 'guide-block-insert';
        const types = [
            ['heading', '标题'], ['paragraph', '段落'], ['note', '提示框'], ['image', '图片'], ['code', '代码块']
        ];
        types.forEach(([type, label]) => {
            const btn = document.createElement('button');
            btn.type = 'button';
            btn.textContent = '+ ' + label;
            btn.addEventListener('click', () => insertBlock(type, afterBlock));
            wrap.append(btn);
        });
        return wrap;
    }

    function createBlockCard(block, index) {
        const card = document.createElement('div');
        card.className = 'guide-block-card';
        card.dataset.index = String(index);

        // mini toolbar
        const miniBar = document.createElement('div');
        miniBar.className = 'guide-block-toolbar';
        const lbl = document.createElement('span');
        lbl.className = 'guide-block-toolbar-label';
        lbl.textContent = { heading: '标题', paragraph: '段落', note: '提示框', image: '图片', code: '代码' }[block.type] || '段落';
        miniBar.append(lbl);

        if (block.type === 'paragraph' || block.type === 'heading' || block.type === 'note') {
            // bold toggle
            const boldBtn = document.createElement('button');
            boldBtn.type = 'button';
            boldBtn.className = 'guide-bt-btn';
            boldBtn.innerHTML = '<strong>B</strong>';
            boldBtn.title = '加粗选中文字';
            boldBtn.addEventListener('click', () => toggleBoldInBlock(card, block));
            miniBar.append(boldBtn);
            // font size
            const fsSelect = document.createElement('select');
            fsSelect.className = 'guide-tb-select';
            fsSelect.style.cssText = 'min-height:1.75rem;font-size:.75rem;';
            ['small', 'normal', 'large'].forEach(s => {
                const opt = document.createElement('option');
                opt.value = s;
                opt.textContent = { small: '小号', normal: '标准', large: '大号' }[s];
                if ((block.fontSize || 'normal') === s) opt.selected = true;
                fsSelect.append(opt);
            });
            fsSelect.addEventListener('change', () => { block.fontSize = fsSelect.value; dirty = true; });
            miniBar.append(fsSelect);
        }

        // spacer + move/delete
        const spacer = document.createElement('span');
        spacer.className = 'guide-bt-spacer';
        miniBar.append(spacer);

        const moveUp = document.createElement('button');
        moveUp.type = 'button'; moveUp.className = 'guide-bt-btn'; moveUp.textContent = '↑';
        moveUp.disabled = index === 0;
        moveUp.title = '上移';
        moveUp.addEventListener('click', () => moveBlock(index, -1));
        miniBar.append(moveUp);

        const moveDown = document.createElement('button');
        moveDown.type = 'button'; moveDown.className = 'guide-bt-btn'; moveDown.textContent = '↓';
        moveDown.disabled = index === selectedNode().blocks.length - 1;
        moveDown.title = '下移';
        moveDown.addEventListener('click', () => moveBlock(index, 1));
        miniBar.append(moveDown);

        const del = document.createElement('button');
        del.type = 'button'; del.className = 'guide-bt-btn guide-bt-danger'; del.textContent = '×';
        del.title = '删除';
        del.addEventListener('click', () => {
            selectedNode().blocks.splice(index, 1); dirty = true; renderEditor();
        });
        miniBar.append(del);

        card.append(miniBar);

        // body
        const body = document.createElement('div');
        body.className = 'guide-block-body';
        if (block.type === 'image') {
            fillImageBlockBody(body, block);
        } else if (block.type === 'code') {
            fillCodeBlockBody(body, block);
        } else {
            fillTextBlockBody(body, block);
        }
        card.append(body);
        return card;
    }

    function fillTextBlockBody(body, block) {
        const ta = document.createElement('textarea');
        ta.className = 'guide-block-textarea';
        ta.value = block.text || '';
        const fs = block.fontSize || 'normal';
        if (fs !== 'normal') ta.classList.add('fs-' + fs);
        ta.placeholder = { heading: '输入标题…', paragraph: '输入正文…', note: '输入提示内容…' }[block.type] || '输入内容…';
        ta.addEventListener('input', () => { block.text = ta.value; dirty = true; });
        // focus handler to track active block for bold toggle
        ta.addEventListener('focus', () => {
            document.querySelectorAll('.guide-block-card').forEach(c => c.classList.remove('guide-block-focused'));
            ta.closest('.guide-block-card')?.classList.add('guide-block-focused');
        });
        body.append(ta);
    }

    function fillCodeBlockBody(body, block) {
        const wrap = document.createElement('div');
        wrap.className = 'guide-code-block';
        const langRow = document.createElement('div');
        langRow.className = 'guide-code-lang-wrap';
        const langLabel = document.createElement('span');
        langLabel.className = 'guide-code-lang-label';
        langLabel.textContent = '语言:';
        langRow.append(langLabel);
        const langInput = document.createElement('input');
        langInput.type = 'text';
        langInput.className = 'guide-code-lang-input';
        langInput.value = block.language || '';
        langInput.placeholder = 'javascript';
        langInput.addEventListener('input', () => { block.language = langInput.value; dirty = true; });
        langRow.append(langInput);
        wrap.append(langRow);
        const ta = document.createElement('textarea');
        ta.value = block.text || '';
        ta.placeholder = '粘贴代码…';
        ta.addEventListener('input', () => { block.text = ta.value; dirty = true; });
        wrap.append(ta);
        body.append(wrap);
    }

    function fillImageBlockBody(body, block) {
        const img = document.createElement('img');
        img.className = 'guide-block-image-preview';
        img.src = imageBase + encodeURIComponent(block.imageId);
        img.alt = block.alt || '';
        img.style.width = `${block.width || 100}%`;
        body.append(img);

        const controls = document.createElement('div');
        controls.className = 'guide-image-controls';
        const wlbl = document.createElement('label');
        wlbl.innerHTML = `宽度：<span>${block.width || 100}</span>%`;
        const range = document.createElement('input');
        range.type = 'range'; range.min = '15'; range.max = '100'; range.step = '1'; range.value = String(block.width || 100);
        range.addEventListener('input', () => {
            block.width = Number(range.value); img.style.width = `${block.width}%`;
            wlbl.querySelector('span').textContent = block.width; dirty = true;
        });
        controls.append(wlbl, range);
        const altInp = document.createElement('input');
        altInp.type = 'text'; altInp.placeholder = '图片说明（可选）'; altInp.value = block.alt || '';
        altInp.addEventListener('input', () => { block.alt = altInp.value; dirty = true; });
        controls.append(altInp);
        const capInp = document.createElement('input');
        capInp.type = 'text'; capInp.placeholder = '图片注释（可选）'; capInp.value = block.caption || '';
        capInp.addEventListener('input', () => { block.caption = capInp.value; dirty = true; });
        controls.append(capInp);
        body.append(controls);
    }

    function toggleBoldInBlock(card, block) {
        const ta = card.querySelector('textarea');
        if (!ta) return;
        const start = ta.selectionStart;
        const end = ta.selectionEnd;
        if (start === end) { showStatus('请先选中要加粗的文字', true); return; }
        if (!block.boldRanges) block.boldRanges = [];
        // Check if this exact range is already fully bold
        const isFullyBold = block.boldRanges.some(([s, e]) => s <= start && e >= end);
        if (isFullyBold) {
            // Unbold: remove ranges that are entirely within selection, split partially overlapping ones
            const newRanges = [];
            for (const [s, e] of block.boldRanges) {
                if (e <= start || s >= end) { newRanges.push([s, e]); continue; }
                if (s < start) newRanges.push([s, start]);
                if (e > end) newRanges.push([end, e]);
            }
            block.boldRanges = newRanges;
        } else {
            block.boldRanges.push([start, end]);
        }
        dirty = true;
    }

    /* ---- Block operations ---- */
    function insertBlock(type, afterBlock) {
        const node = selectedNode();
        if (!node) return;
        if (type === 'image') {
            pendingAfterBlock = afterBlock;
            pendingImageNodeId = node.id;
            uploadInput.click();
            return;
        }
        const block = { type, text: '' };
        if (type === 'code') { block.language = ''; }
        const idx = afterBlock ? node.blocks.indexOf(afterBlock) + 1 : node.blocks.length;
        node.blocks.splice(idx, 0, block);
        dirty = true;
        renderEditor();
        // focus the new textarea
        setTimeout(() => {
            const cards = blocksContainer.querySelectorAll('.guide-block-card');
            const card = cards[idx];
            if (card) card.querySelector('textarea')?.focus();
        }, 50);
    }

    function moveBlock(index, delta) {
        const blocks = selectedNode().blocks;
        const target = index + delta;
        if (target < 0 || target >= blocks.length) return;
        [blocks[index], blocks[target]] = [blocks[target], blocks[index]];
        dirty = true;
        renderEditor();
    }

    function chooseImage() {
        if (uploading || !editing) return;
        const node = selectedNode();
        if (!node) return;
        pendingImageNodeId = node.id;
        pendingAfterBlock = null;
        uploadInput.click();
    }

    /* ---- Save ---- */
    async function save() {
        if (uploading || saving) return;
        const node = selectedNode();
        if (node && !node.title.trim()) { showStatus('目录标题不能为空。', true); nameInput.focus(); return; }
        saving = true;
        document.getElementById('guide-save').disabled = true;
        try {
            const snapshot = await request(apiUrl, {
                method: 'PUT', headers: { ...csrf, 'Content-Type': 'application/json' },
                body: JSON.stringify({ version, nodes })
            });
            version = snapshot.version;
            dirty = false;
            showStatus('攻略已保存并发布。');
            renderTree();
            renderContent(selectedNode());
        } catch (error) { showStatus(error.message, true); }
        finally { saving = false; document.getElementById('guide-save').disabled = false; }
    }

    /* ---- Node selection ---- */
    function selectNode(id) {
        if (selectedId === id || uploading || saving) return;
        if (editing && dirty) {
            if (!window.confirm('有未保存的修改，确定切换目录吗？')) return;
        }
        selectedId = id;
        dirty = false;
        title.textContent = (selectedNode() || {}).title || '攻略专区';
        renderTree();
        renderContent(selectedNode());
        if (editing) renderEditor();
    }

    /* ---- Initial load ---- */
    async function load() {
        try {
            const snapshot = await request(apiUrl);
            version = snapshot.version;
            nodes.splice(0, nodes.length, ...(snapshot.nodes || []));
            if (!nodes.some(n => n.id === selectedId)) selectedId = nodes[0]?.id || null;
            renderTree();
            renderContent(selectedNode());
            if (isAdmin) editToggle.hidden = false;
        } catch (error) {
            showStatus(error.message, true);
            contentArea.textContent = '攻略暂时无法加载，请稍后重试。';
        }
    }

    /* ---- Event bindings ---- */
    if (isAdmin) {
        sidebarAdmin.hidden = false;
        editToggle.hidden = false;

        // edit toggle
        editToggle.addEventListener('click', () => {
            if (editing) { exitEditMode(); } else { enterEditMode(); }
        });

        // cancel
        document.getElementById('guide-edit-cancel').addEventListener('click', () => exitEditMode());

        // toolbar: bold (active block's textarea)
        document.getElementById('guide-tb-bold').addEventListener('click', () => {
            const focused = blocksContainer.querySelector('.guide-block-focused textarea');
            if (!focused) { showStatus('请先点击要编辑的段落。', true); return; }
            const card = focused.closest('.guide-block-card');
            const idx = Number(card.dataset.index);
            const block = selectedNode().blocks[idx];
            if (!block) return;
            toggleBoldInBlock(card, block);
        });

        // toolbar: font size
        document.getElementById('guide-tb-fontsize').addEventListener('change', () => {
            const focused = blocksContainer.querySelector('.guide-block-focused');
            if (!focused) return;
            const idx = Number(focused.dataset.index);
            const block = selectedNode().blocks[idx];
            if (!block || block.type === 'image' || block.type === 'code') return;
            block.fontSize = document.getElementById('guide-tb-fontsize').value;
            dirty = true;
        });

        // toolbar: insert image
        document.getElementById('guide-tb-image').addEventListener('click', () => chooseImage());

        // toolbar: insert code
        document.getElementById('guide-tb-code').addEventListener('click', () => {
            if (!editing) return;
            const node = selectedNode();
            if (!node) return;
            node.blocks.push({ type: 'code', text: '', language: '' });
            dirty = true;
            renderEditor();
            setTimeout(() => {
                const last = blocksContainer.querySelector('.guide-block-card:last-of-type textarea');
                if (last) last.focus();
            }, 50);
        });

        // toolbar: add heading
        document.getElementById('guide-tb-add-heading').addEventListener('click', () => {
            if (!editing) return;
            const node = selectedNode();
            if (!node) return;
            node.blocks.push({ type: 'heading', text: '' });
            dirty = true;
            renderEditor();
            setTimeout(() => {
                const last = blocksContainer.querySelector('.guide-block-card:last-of-type textarea');
                if (last) last.focus();
            }, 50);
        });

        // toolbar: add paragraph
        document.getElementById('guide-tb-add-para').addEventListener('click', () => {
            if (!editing) return;
            const node = selectedNode();
            if (!node) return;
            node.blocks.push({ type: 'paragraph', text: '' });
            dirty = true;
            renderEditor();
            setTimeout(() => {
                const last = blocksContainer.querySelector('.guide-block-card:last-of-type textarea');
                if (last) last.focus();
            }, 50);
        });

        // toolbar: add note
        document.getElementById('guide-tb-add-note').addEventListener('click', () => {
            if (!editing) return;
            const node = selectedNode();
            if (!node) return;
            node.blocks.push({ type: 'note', text: '' });
            dirty = true;
            renderEditor();
            setTimeout(() => {
                const last = blocksContainer.querySelector('.guide-block-card:last-of-type textarea');
                if (last) last.focus();
            }, 50);
        });

        // save
        document.getElementById('guide-save').addEventListener('click', save);

        // sidebar: add root node
        document.getElementById('guide-add-root').addEventListener('click', () => {
            if (editing && dirty) { if (!window.confirm('有未保存的修改，确定新建目录吗？')) return; }
            dirty = false;
            const node = { id: randomId(), parentId: null, title: '新攻略目录', blocks: [] };
            nodes.push(node); dirty = true; selectedId = node.id;
            renderTree(); renderContent(node);
            if (editing) renderEditor();
            nameInput.focus();
        });

        // sidebar: add child
        document.getElementById('guide-add-child').addEventListener('click', () => {
            if (editing && dirty) { if (!window.confirm('有未保存的修改，确定新建子目录吗？')) return; }
            const parent = selectedNode();
            if (!parent || parent.parentId) return;
            dirty = false;
            const node = { id: randomId(), parentId: parent.id, title: '新子目录', blocks: [] };
            nodes.splice(nodes.indexOf(parent) + 1, 0, node); dirty = true; selectedId = node.id;
            renderTree(); renderContent(node);
            if (editing) renderEditor();
            nameInput.focus();
        });

        // sidebar: title input
        nameInput.addEventListener('input', () => {
            const node = selectedNode(); if (!node) return;
            node.title = nameInput.value; dirty = true; renderTree();
        });

        // sidebar: move up/down
        document.getElementById('guide-up').addEventListener('click', () => shiftNode(-1));
        document.getElementById('guide-down').addEventListener('click', () => shiftNode(1));

        // sidebar: delete node
        document.getElementById('guide-remove').addEventListener('click', () => {
            const node = selectedNode(); if (!node) return;
            const children = nodes.filter(n => n.parentId === node.id);
            if (!window.confirm(`确定删除"${node.title}"${children.length ? '及其子目录' : ''}吗？`)) return;
            const removeIds = new Set([node.id, ...children.map(c => c.id)]);
            for (let i = nodes.length - 1; i >= 0; i--) if (removeIds.has(nodes[i].id)) nodes.splice(i, 1);
            dirty = true; selectedId = nodes[0]?.id || null;
            renderTree(); renderContent(selectedNode());
            if (editing) renderEditor();
        });

        // image upload
        uploadInput.addEventListener('change', async e => {
            const file = e.target.files[0]; e.target.value = '';
            if (!file || !pendingImageNodeId) return;
            if (file.size > 2 * 1024 * 1024 || !['image/png', 'image/jpeg', 'image/webp'].includes(file.type)) {
                showStatus('图片仅支持 PNG、JPEG 或 WebP，且文件不能超过 2MB。', true);
                pendingImageNodeId = null; pendingAfterBlock = null; return;
            }
            const formData = new FormData(); formData.append('file', file);
            uploading = true; document.getElementById('guide-save').disabled = true;
            try {
                const result = await request(`${apiUrl}/images`, { method: 'POST', headers: csrf, body: formData });
                const imgBlock = { type: 'image', imageId: result.id, width: 100, alt: '', caption: '' };
                const node = nodes.find(n => n.id === pendingImageNodeId);
                if (!node) { showStatus('目录已被移除，图片上传成功但未插入。', true); return; }
                const idx = pendingAfterBlock ? node.blocks.indexOf(pendingAfterBlock) + 1 : node.blocks.length;
                node.blocks.splice(Math.max(0, idx), 0, imgBlock);
                dirty = true; renderEditor(); showStatus('图片已上传并插入。');
            } catch (error) { showStatus(error.message, true); }
            finally { uploading = false; pendingImageNodeId = null; pendingAfterBlock = null; document.getElementById('guide-save').disabled = false; }
        });

        // keyboard shortcut: Ctrl+S to save
        document.addEventListener('keydown', e => {
            if (e.ctrlKey && e.key === 's' && editing && !saving) {
                e.preventDefault(); save();
            }
        });
    }

    /* ---- Node shift ---- */
    function shiftNode(direction) {
        const node = selectedNode(); if (!node) return;
        const siblings = nodes.filter(n => n.parentId === node.parentId);
        const index = siblings.indexOf(node);
        const target = index + direction;
        if (target < 0 || target >= siblings.length) return;
        [nodes[nodes.indexOf(siblings[Math.min(index, target)])], nodes[nodes.indexOf(siblings[Math.max(index, target)])]]
            = [nodes[nodes.indexOf(siblings[Math.max(index, target)])], nodes[nodes.indexOf(siblings[Math.min(index, target)])]];
        dirty = true; renderTree();
    }

    /* ---- kick off ---- */
    load();
})();
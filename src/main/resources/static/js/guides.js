(() => {
    const byId = id => document.getElementById(id);
    const page = byId('guide-page');
    if (!page) return;

    const {api, images, admin, header, csrf} = page.dataset;
    const isAdmin = admin === 'true';
    const headers = {[header || 'X-CSRF-TOKEN']: csrf || ''};
    const tree = byId('guide-tree');
    const title = byId('guide-title');
    const content = byId('guide-content');
    const status = byId('guide-status');
    const editor = byId('guide-editor');
    const source = byId('guide-markdown');
    const preview = byId('guide-preview');
    const previewToggle = byId('guide-preview-toggle');
    const editToggle = byId('guide-edit-toggle');
    const upload = byId('guide-upload');
    const saveButton = byId('guide-save');
    const formatButtons = [...document.querySelectorAll('[data-format]')];
    const addDialog = byId('guide-add-dialog');
    const addForm = byId('guide-add-form');
    const addName = byId('guide-add-name');
    const addRoot = byId('guide-add-root');
    const addError = byId('guide-add-error');
    let pendingAdd = null;
    let activeMenu = null;
    const expandedFolders = new Set();
    const maxLength = 200000;
    let version = 0, published = [], nodes = [], selectedId;
    let editing = false, busy = false, previewing = false;

    const FOLDER = 'folder';
    const GUIDE = 'guide';
    const isFolder = node => node?.type === FOLDER;
    const findNode = id => nodes.find(node => node.id === id);
    const selected = () => nodes.find(node => node.id === selectedId && node.type === GUIDE);
    const directory = list => list.map(({id, parentId, title, type}) => ({id, parentId, title, type}));
    const blocksFor = id => published.find(node => node.id === id)?.blocks;
    const contentDirty = node => node?.type === GUIDE
        && JSON.stringify(node.blocks) !== JSON.stringify(blocksFor(node.id) ?? []);
    const hasDraft = () => nodes.some(contentDirty);
    const el = (tag, text, className) => {
        const element = document.createElement(tag);
        if (text != null) element.textContent = text;
        if (className) element.className = className;
        return element;
    };
    const icon = (key, className = '') => {
        const element = el('i', null, `fa fa-${key} ${className}`);
        element.setAttribute('aria-hidden', 'true');
        return element;
    };
    const guidesIcons = [
        [/入门|新手/, 'book'], [/PVE/i, 'pencil'], [/推荐/, 'star-o'], [/体系/, 'shield'],
        [/缔约/, 'pencil'], [/辅助/, 'magic'], [/资源/, 'link'], [/挑战/, 'bullseye'], [/问题/, 'question-circle-o']
    ];
    const iconFor = label => guidesIcons.find(([pattern]) => pattern.test(label))?.[1] || 'file-text-o';
    function message(text, error = false) {
        status.textContent = text;
        status.hidden = !text;
        status.classList.toggle('is-error', error);
    }
    async function request(url, options) {
        const response = await fetch(url, {credentials: 'same-origin', ...options});
        if (response.redirected) throw new Error('登录状态已过期，请重新登录。');
        if (!response.ok) {
            if (response.status === 409) throw new Error('攻略已被其他管理员更新，请备份草稿后刷新页面。');
            const body = await response.json().catch(() => ({}));
            throw new Error(body.message || `请求失败（${response.status}）`);
        }
        return response.json();
    }
    function closeDirectoryMenu(restoreFocus = false) {
        if (!activeMenu) return;
        const {toggle, menu} = activeMenu;
        activeMenu = null;
        menu.hidden = true;
        toggle.setAttribute('aria-expanded', 'false');
        if (restoreFocus) toggle.focus();
    }
    function childrenOf(node) {
        return nodes.filter(child => child.parentId === node.id);
    }
    function siblingFolders(node) {
        return nodes.filter(other => other.parentId === node.parentId && isFolder(other));
    }
    function focusNode(id) {
        if (id) byId(`guide-node-${id}`)?.focus();
    }
    function renderTree() {
        closeDirectoryMenu();
        const list = el('ul', null, 'guide-tree-list');
        function item(node) {
            const row = el('li', null, `guide-tree-item guide-node-${node.type}`);
            const itemRow = el('div', null, 'guide-tree-row');
            const button = el('button', null, 'guide-tree-button');
            const folder = isFolder(node);
            const expanded = folder && expandedFolders.has(node.id);
            button.id = `guide-node-${node.id}`;
            button.type = 'button';
            if (folder) button.setAttribute('aria-expanded', String(expanded));
            if (node.id === selectedId) button.setAttribute('aria-current', folder ? 'true' : 'page');
            const nodeIcon = folder ? (expanded ? 'folder-open-o' : 'folder-o') : 'file-text-o';
            button.append(icon(nodeIcon), el('span', node.title || (folder ? '未命名目录' : '未命名攻略')),
                icon('angle-right', 'guide-tree-arrow'));
            button.addEventListener('click', () => select(node.id));
            itemRow.append(button);
            if (isAdmin && folder) {
                const actions = el('div', null, 'guide-tree-actions');
                const toggle = el('button', '⋯', 'guide-tree-actions-toggle');
                toggle.type = 'button';
                toggle.setAttribute('aria-label', `目录「${node.title || '未命名目录'}」操作`);
                toggle.setAttribute('aria-expanded', 'false');
                const menu = el('div', null, 'guide-tree-actions-menu');
                menu.hidden = true;
                const addChild = el('button', '新增子目录');
                const addGuide = el('button', '新增攻略');
                const moveUp = el('button', '上移');
                const moveDown = el('button', '下移');
                const remove = el('button', '删除', 'guide-btn-danger');
                const buttons = node.parentId ? [addGuide, moveUp, moveDown, remove]
                    : [addChild, addGuide, moveUp, moveDown, remove];
                buttons.forEach(action => {
                    action.type = 'button';
                    menu.append(action);
                });
                const siblings = siblingFolders(node);
                moveUp.dataset.unavailable = String(siblings[0]?.id === node.id);
                moveDown.dataset.unavailable = String(siblings.at(-1)?.id === node.id);
                [addChild, moveUp, moveDown].forEach(action => {
                    action.disabled = action.dataset.unavailable === 'true';
                });
                addChild.addEventListener('click', () => openAddDialog(node.id, FOLDER));
                addGuide.addEventListener('click', () => openAddDialog(node.id, GUIDE));
                moveUp.addEventListener('click', () => shiftNode(node.id, -1));
                moveDown.addEventListener('click', () => shiftNode(node.id, 1));
                remove.addEventListener('click', () => removeNode(node.id));
                const closeMenu = () => {
                    if (activeMenu?.menu === menu) closeDirectoryMenu();
                    else menu.hidden = true;
                };
                const openMenu = (pinned = false) => {
                    if (busy) return;
                    closeDirectoryMenu();
                    activeMenu = {toggle, menu, pinned};
                    menu.hidden = false;
                    toggle.setAttribute('aria-expanded', 'true');
                };
                toggle.addEventListener('click', () => {
                    if (activeMenu?.menu === menu && activeMenu.pinned) closeMenu();
                    else openMenu(true);
                });
                actions.addEventListener('pointerenter', event => {
                    if (event.pointerType === 'mouse' && !activeMenu?.pinned) openMenu();
                });
                actions.addEventListener('pointerleave', () => {
                    if (!activeMenu?.pinned && !actions.contains(document.activeElement)) closeMenu();
                });
                actions.addEventListener('focusout', event => {
                    if (!actions.contains(event.relatedTarget) && !actions.matches(':hover')) closeMenu();
                });
                menu.addEventListener('click', event => {
                    const action = event.target.closest('button');
                    if (action && !action.disabled) closeMenu();
                });
                actions.append(toggle, menu);
                itemRow.append(actions);
            }
            row.append(itemRow);
            if (folder && expanded) {
                const childList = el('ul', null, 'guide-tree-children');
                for (const child of childrenOf(node)) childList.append(item(child));
                row.append(childList);
            }
            return row;
        }
        for (const folder of nodes.filter(node => !node.parentId && isFolder(node))) list.append(item(folder));
        tree.replaceChildren(list);
        if (!list.childElementCount) tree.append(el('p', '暂无攻略目录', 'guide-empty'));
    }

    // Render only known Markdown constructs as DOM nodes. Do not interpret raw HTML.
    const imageRef = /^(?:guides\/images\/|\/(?:[^/]+\/)*guides\/images\/)([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})$/;
    const inlinePattern = /\\([\\`*_{}\[\]()#+\-.!>|~"])|(`+)([^`]+?)\2(?!`)|(!?)\[((?:\\.|[^\]\\])*)\]\(([^\s()]+)(?: "((?:\\.|[^"\\])*)")?\)(?:\{width=(\d{2,3})%\})?|\*\*([^*\n]+)\*\*|__([^_\n]+)__|\*([^*\n]+)\*|_([^_\n]+)_|~~([^~\n]+)~~/g;
    const unescape = text => text.replace(/\\([\\`*_{}\[\]()#+\-.!>|~"])/g, '$1');
    function safeUrl(value, image) {
        const local = image && value.match(imageRef);
        if (local) return images + local[1];
        try {
            const url = new URL(value, window.location.href);
            return ['http:', 'https:'].includes(url.protocol) ? url.href : null;
        } catch { return null; }
    }
    function appendInline(parent, text, depth = 0) {
        if (depth > 4) { parent.append(unescape(text)); return; }
        let index = 0;
        for (const match of text.matchAll(inlinePattern)) {
            const [original, escaped, ticks, code, bang, label, target, caption, width,
                bold, boldAlt, italic, italicAlt, strike] = match;
            parent.append(unescape(text.slice(index, match.index)));
            index = match.index + original.length;
            if (escaped) { parent.append(escaped); continue; }
            if (ticks) { parent.append(el('code', code)); continue; }
            if (target) {
                const url = safeUrl(target, bang);
                if (!url) { parent.append(original); continue; }
                if (bang) {
                    const img = el('img');
                    img.src = url;
                    img.alt = unescape(label);
                    img.loading = 'lazy';
                    img.decoding = 'async';
                    if (caption) img.title = unescape(caption);
                    if (width) img.style.width = `${Math.max(15, Math.min(100, +width))}%`;
                    parent.append(img);
                } else {
                    const link = el('a');
                    link.href = url;
                    if (caption) link.title = unescape(caption);
                    appendInline(link, label, depth + 1);
                    parent.append(link);
                }
                continue;
            }
            const styled = el(bold || boldAlt ? 'strong' : strike ? 'del' : 'em');
            appendInline(styled, bold || boldAlt || strike || italic || italicAlt, depth + 1);
            parent.append(styled);
        }
        parent.append(unescape(text.slice(index)));
    }
    const heading = /^ {0,3}(#{1,6})\s+(.+)$/;
    const listItem = /^ {0,3}([-+*]|\d+[.)])\s+(.+)$/;
    const quote = /^ {0,3}> ?(.*)$/;
    const fence = /^ {0,3}(`{3,}|~{3,})\s*(.*?)\s*$/;
    const rule = /^ {0,3}(-{3,}|\*{3,}|_{3,})\s*$/;
    function renderMarkdown(markdown, parent, depth = 0) {
        const lines = markdown.replace(/\r\n?/g, '\n').split('\n');
        for (let i = 0; i < lines.length;) {
            const line = lines[i++];
            if (!line.trim()) continue;
            const section = line.match(heading);
            const marker = line.match(fence);
            const item = line.match(listItem);
            if (marker) {
                const [ , delimiter, language] = marker;
                const code = [];
                while (i < lines.length) {
                    const end = lines[i].match(fence);
                    if (end && end[1][0] === delimiter[0] && end[1].length >= delimiter.length && !end[2]) { i++; break; }
                    code.push(lines[i++]);
                }
                parent.append(codeBlock(code.join('\n'), language));
            } else if (section) {
                const h = el(`h${Math.min(section[1].length + 2, 6)}`);
                appendInline(h, section[2].replace(/\s+#+\s*$/, ''));
                parent.append(h);
            } else if (rule.test(line)) parent.append(el('hr'));
            else if (depth < 6 && quote.test(line)) {
                const linesInQuote = [line.match(quote)[1]];
                while (i < lines.length && quote.test(lines[i])) linesInQuote.push(lines[i++].match(quote)[1]);
                const box = el('blockquote');
                renderMarkdown(linesInQuote.join('\n'), box, depth + 1);
                parent.append(box);
            } else if (item) {
                const ordered = /^\d/.test(item[1]);
                const list = el(ordered ? 'ol' : 'ul');
                if (ordered) list.start = parseInt(item[1], 10);
                let current = item;
                while (current) {
                    const li = el('li');
                    appendInline(li, current[2]);
                    list.append(li);
                    current = lines[i]?.match(listItem);
                    if (!current || ordered !== /^\d/.test(current[1])) break;
                    i++;
                }
                parent.append(list);
            } else {
                const p = el('p');
                appendInline(p, line.trim());
                while (lines[i]?.trim() && ![heading, fence, rule, quote, listItem].some(pattern => pattern.test(lines[i]))) {
                    p.append(el('br'));
                    appendInline(p, lines[i++].trim());
                }
                const picture = p.firstElementChild;
                if (picture?.tagName === 'IMG' && p.childElementCount === 1 && !p.textContent.trim() && picture.title) {
                    const figure = el('figure');
                    figure.append(picture, el('figcaption', picture.title));
                    parent.append(figure);
                } else parent.append(p);
            }
        }
    }
    function codeBlock(text, language) {
        const wrap = el('div', null, 'guide-content-code');
        const bar = el('div', null, 'guide-content-code-header');
        const copy = el('button', '复制');
        copy.type = 'button';
        copy.addEventListener('click', async () => {
            try { await navigator.clipboard.writeText(text); copy.textContent = '已复制'; }
            catch { copy.textContent = '复制失败'; }
        });
        const pre = el('pre');
        pre.append(el('code', text));
        bar.append(el('span', language || '代码'), copy);
        wrap.append(bar, pre);
        return wrap;
    }
    function spans(block) {
        const text = block.text || '';
        const ranges = [...(block.boldRanges || [])].sort((a, b) => a[0] - b[0]);
        const merged = [];
        for (const [start, end] of ranges) {
            const last = merged.at(-1);
            if (last && start <= last[1]) last[1] = Math.max(last[1], end);
            else merged.push([start, end]);
        }
        let cursor = 0;
        const segments = [];
        for (const [start, end] of merged) {
            segments.push([text.slice(cursor, start), false], [text.slice(start, end), true]);
            cursor = end;
        }
        segments.push([text.slice(cursor), false]);
        return segments;
    }
    const escapeMarkdown = text => text.replace(/[\\`*_{}\[\]()#+\-.!>|~"]/g, '\\$&');
    function toSource(node) {
        return (node?.blocks || []).map(block => {
            if (block.type === 'markdown') return block.text;
            if (block.type === 'image') {
                const caption = block.caption ? ` "${escapeMarkdown(block.caption.replace(/\r?\n/g, ' '))}"` : '';
                const width = block.width && block.width !== 100 ? `{width=${block.width}%}` : '';
                return `![${escapeMarkdown((block.alt || '').replace(/\r?\n/g, ' '))}](guides/images/${block.imageId}${caption})${width}`;
            }
            if (block.type === 'code') {
                const ticks = '`'.repeat(Math.max(3, ...(block.text.match(/`+/g) || []).map(run => run.length + 1)));
                return `${ticks}${block.language || ''}\n${block.text}\n${ticks}`;
            }
            const text = spans(block).map(([part, bold]) => bold
                ? part.split('\n').map(line => line ? `**${escapeMarkdown(line)}**` : '').join('\n') : escapeMarkdown(part)).join('');
            if (block.type === 'heading') return `# ${text}`;
            if (block.type === 'note') return text.split('\n').map(line => `> ${line}`).join('\n');
            return text;
        }).join('\n\n');
    }
    function renderContent() {
        const node = selected();
        const folder = findNode(selectedId);
        title.textContent = node?.title || folder?.title || '攻略专区';
        byId('guide-title-icon').className = `fa fa-${node ? iconFor(node.title) : 'folder-open-o'}`;
        content.replaceChildren();
        if (!node) {
            const hint = !nodes.length ? '暂无攻略目录。' : !folder ? '展开左侧目录，选择攻略查看正文。'
                : childrenOf(folder).length ? '请选择目录下的攻略查看正文。' : '此目录暂无内容。';
            content.append(el('p', hint, 'guide-empty'));
            return;
        }
        const savedBlocks = blocksFor(node.id) ?? [];
        if (!savedBlocks.length) {
            content.append(el('p', '该攻略暂时没有正文。', 'guide-empty'));
            return;
        }
        for (const block of savedBlocks) {
            if (block.type === 'markdown') renderMarkdown(block.text, content);
            else if (block.type === 'code') content.append(codeBlock(block.text, block.language));
            else if (block.type === 'image') {
                const figure = el('figure');
                const img = el('img');
                img.src = images + encodeURIComponent(block.imageId);
                img.alt = block.alt || '';
                img.loading = 'lazy';
                img.decoding = 'async';
                img.style.width = `${Math.max(15, Math.min(100, Number(block.width) || 100))}%`;
                figure.append(img);
                if (block.caption) figure.append(el('figcaption', block.caption));
                content.append(figure);
            } else {
                const part = el(block.type === 'heading' ? 'h3' : block.type === 'note' ? 'blockquote' : 'p', null, `guide-legacy fs-${block.fontSize || 'normal'}`);
                spans(block).forEach(([text, bold]) => part.append(bold ? el('strong', text) : text));
                content.append(part);
            }
        }
    }
    function setPreview(active) {
        previewing = active;
        source.hidden = active || !selected();
        preview.hidden = !active;
        previewToggle.textContent = active ? '返回编辑' : '预览';
        previewToggle.setAttribute('aria-pressed', String(active));
        if (!active) return;
        preview.replaceChildren();
        if (source.value.trim()) renderMarkdown(source.value, preview);
        else preview.append(el('p', '暂无内容可预览。', 'guide-empty'));
    }
    function syncControls() {
        if (!isAdmin) return;
        const node = selected();
        byId('guide-toolbar').hidden = !editing || !node;
        addRoot.disabled = busy;
        addName.readOnly = busy;
        byId('guide-add-confirm').disabled = busy;
        byId('guide-add-cancel').disabled = busy;
        for (const button of tree.querySelectorAll('.guide-tree-actions-toggle')) button.disabled = busy;
        for (const button of tree.querySelectorAll('.guide-tree-actions-menu button')) {
            button.disabled = busy || button.dataset.unavailable === 'true';
        }
        editToggle.hidden = !node;
        editToggle.disabled = busy;
        editToggle.querySelector('span').textContent = editing ? '退出编辑' : '编辑';
        for (const button of formatButtons) button.disabled = busy || !node || previewing;
        byId('guide-tb-image').disabled = busy || !node || previewing;
        previewToggle.disabled = busy || !node;
        saveButton.disabled = busy || !contentDirty(node) || !blocksFor(node?.id);
        saveButton.title = node && !blocksFor(node.id) ? '请先保存目录，再保存正文' : '';
        source.readOnly = busy;
        editor.hidden = !editing;
        content.hidden = editing;
        byId('guide-markdown-help').hidden = !node;
    }
    function refresh() {
        renderTree();
        renderContent();
        if (!isAdmin) return;
        if (editing) source.value = toSource(selected());
        setPreview(false);
        syncControls();
    }
    function select(id) {
        const node = findNode(id);
        if (busy || !node) return;
        const folder = isFolder(node);
        if (!folder && selectedId === id) return;
        if (editing && hasDraft() && !window.confirm('切换节点将放弃尚未保存的正文修改，是否继续？')) return;
        if (folder) {
            if (expandedFolders.has(id)) expandedFolders.delete(id);
            else expandedFolders.add(id);
        }
        selectedId = id;
        editing = false;
        if (hasDraft()) nodes = structuredClone(published);
        message('');
        refresh();
        focusNode(id);
    }
    function startEditing() {
        if (!selected()) return;
        editing = true;
        message('');
        refresh();
        source.focus();
    }
    function cancelEditing() {
        if (busy || (hasDraft() && !window.confirm('确定放弃尚未保存的修改吗？'))) return;
        editing = false;
        nodes = structuredClone(published);
        message('');
        refresh();
    }
    function applyFormat(kind) {
        if (busy || !editing || !selected() || previewing) return;
        const value = source.value;
        let start = source.selectionStart, end = source.selectionEnd;
        let text = value.slice(start, end);
        let prefix = '', suffix = '', selectStart = 0;
        if (kind === 'bold') {
            text = text || '加粗文字';
            const wrap = line => line.trim() ? line.replace(/^(\s*)(\S(?:.*\S)?)(\s*)$/, '$1**$2**$3') : line;
            if (text.includes('\n')) text = text.split('\n').map(wrap).join('\n');
            else { prefix = '**'; suffix = '**'; }
        } else if (kind === 'link') {
            const input = window.prompt('请输入链接地址（以 https:// 或 http:// 开头）', 'https://');
            if (input === null) { source.focus(); return; }
            const url = /^https?:\/\//i.test(input.trim()) && safeUrl(input.trim(), false);
            if (!url) { message('请输入有效的 HTTP 或 HTTPS 链接。', true); source.focus(); return; }
            text = escapeMarkdown(text.trim().replace(/\n/g, ' ') || '链接文字');
            prefix = '[';
            suffix = `](${url.replace(/[()]/g, character => character === '(' ? '%28' : '%29')})`;
        } else if (kind === 'code') {
            text = text || '在这里写代码';
            const fence = '`'.repeat(text.match(/`+/g)?.reduce((size, run) => Math.max(size, run.length + 1), 3) || 3);
            prefix = (start > 0 && value[start - 1] !== '\n' ? '\n' : '') + fence + '\n';
            suffix = '\n' + fence + (end < value.length && value[end] !== '\n' ? '\n' : '');
        } else if (['heading', 'quote', 'list', 'ordered'].includes(kind)) {
            start = start === 0 ? 0 : value.lastIndexOf('\n', start - 1) + 1;
            const lastNewline = value.indexOf('\n', end > start && value[end - 1] === '\n' ? end - 1 : end);
            end = lastNewline === -1 ? value.length : lastNewline;
            const body = value.slice(start, end) || ({heading: '小节标题', quote: '在这里写提示内容'}[kind] || '列表内容');
            let item = 0;
            text = body.split('\n').map(line => {
                if (!line.trim()) return line;
                const marker = kind === 'heading' ? '# ' : kind === 'quote' ? '> ' : kind === 'ordered' ? `${++item}. ` : '- ';
                if (!selectStart) selectStart = marker.length;
                return marker + line.replace(/^\s*(?:#{1,6}\s+|>\s*|[-+*]\s+|\d+[.)]\s+)?/, '');
            }).join('\n');
            if (text.includes('\n')) selectStart = 0;
        } else return;
        if (value.length - (end - start) + prefix.length + text.length + suffix.length > maxLength) {
            message('单篇攻略的 Markdown 内容不能超过 200000 字符。', true);
            source.focus();
            return;
        }
        source.setRangeText(prefix + text + suffix, start, end, 'end');
        source.focus();
        source.setSelectionRange(start + prefix.length + selectStart, start + prefix.length + text.length);
        recordSource();
        message('');
    }
    function recordSource() {
        const node = selected();
        if (!node) return;
        node.blocks = source.value.trim() ? [{type: 'markdown', text: source.value}] : [];
        syncControls();
    }
    async function saveDirectory(nextNodes, {selection = selectedId, revealParent = null, focusId = null,
        onError = null} = {}) {
        if (busy) return false;
        closeDirectoryMenu();
        busy = true;
        syncControls();
        try {
            const snapshot = await request(`${api}/directory`, {
                method: 'PUT', headers: {...headers, 'Content-Type': 'application/json'},
                body: JSON.stringify({version, nodes: directory(nextNodes)})
            });
            version = snapshot.version;
            published = snapshot.nodes;
            nodes = nextNodes;
            selectedId = selection;
            if (!selected()) editing = false;
            const remaining = new Set(nodes.map(node => node.id));
            for (const id of expandedFolders) {
                if (!remaining.has(id)) expandedFolders.delete(id);
            }
            let ancestorId = revealParent;
            while (ancestorId) {
                expandedFolders.add(ancestorId);
                ancestorId = findNode(ancestorId)?.parentId;
            }
            refresh();
            focusNode(focusId);
            message('攻略目录已保存。');
            return true;
        } catch (error) {
            if (onError) onError(error.message);
            else message(error.message, true);
            return false;
        } finally {
            busy = false;
            syncControls();
        }
    }
    async function saveContent() {
        const node = selected();
        if (busy || !editing || !contentDirty(node) || !blocksFor(node?.id)) return;
        if (node.blocks.some(block => block.type === 'markdown' && block.text.length > maxLength)) {
            message('单篇攻略的 Markdown 内容不能超过 200000 字符。', true);
            return;
        }
        busy = true;
        syncControls();
        try {
            const snapshot = await request(`${api}/content/${encodeURIComponent(node.id)}`, {
                method: 'PUT', headers: {...headers, 'Content-Type': 'application/json'},
                body: JSON.stringify({version, blocks: node.blocks})
            });
            version = snapshot.version;
            published = snapshot.nodes;
            refresh();
            message('当前攻略正文已保存。');
        } catch (error) { message(error.message, true); }
        finally { busy = false; syncControls(); }
    }
    function openAddDialog(parentId, type) {
        if (busy) return;
        const parent = parentId ? findNode(parentId) : null;
        if (parentId && !isFolder(parent)) return;
        if (type === FOLDER && parent?.parentId) return;
        pendingAdd = {parentId, type};
        addName.value = '';
        addName.placeholder = type === GUIDE ? '输入攻略名称' : '输入目录名称';
        addError.textContent = '';
        byId('guide-add-title').textContent = type === GUIDE ? '新增攻略' : '新增目录';
        byId('guide-add-label').textContent = type === GUIDE ? '攻略名称' : '目录名称';
        byId('guide-add-parent').textContent = parent ? `上级目录：${parent.title}` : '';
        byId('guide-add-parent').hidden = !parent;
        byId('guide-add-confirm').textContent = type === GUIDE ? '确认新增攻略' : '确认新增目录';
        addDialog.showModal();
        addName.focus();
    }
    function addNode(parentId, type, titleText) {
        const titleValue = titleText.trim();
        const parent = parentId ? findNode(parentId) : null;
        if (busy || !titleValue || parentId && !isFolder(parent)
                || type === FOLDER && parent?.parentId || type === GUIDE && !parent) return;
        const id = globalThis.crypto.randomUUID?.() || '10000000-1000-4000-8000-100000000000'.replace(/[018]/g,
            digit => (+digit ^ globalThis.crypto.getRandomValues(new Uint8Array(1))[0] & 15 >> +digit / 4).toString(16));
        const node = {id, parentId, title: titleValue, type};
        if (type === GUIDE) node.blocks = [];
        const nextNodes = [...nodes, node];
        addError.textContent = '';
        const selection = editing ? selectedId : type === GUIDE ? id : parentId || id;
        return saveDirectory(nextNodes, {
            selection,
            revealParent: parentId,
            onError: error => { addError.textContent = error; }
        }).then(saved => saved ? id : null);
    }
    function shiftNode(id, direction) {
        const node = findNode(id);
        if (busy || !isFolder(node)) return;
        const siblings = siblingFolders(node);
        const index = siblings.indexOf(node);
        const other = siblings[index + direction];
        if (!other) return;
        const nextNodes = [...nodes];
        const from = nodes.indexOf(node), to = nodes.indexOf(other);
        [nextNodes[from], nextNodes[to]] = [nextNodes[to], nextNodes[from]];
        saveDirectory(nextNodes, {focusId: id});
    }
    function removeNode(id) {
        const node = findNode(id);
        if (busy || !isFolder(node) || !window.confirm(`确定删除目录「${node.title}」及其所有子目录和攻略？此操作会立即生效。`)) return;
        const removed = new Set([node.id]);
        let changed = true;
        while (changed) {
            changed = false;
            for (const candidate of nodes) {
                if (!removed.has(candidate.id) && removed.has(candidate.parentId)) {
                    removed.add(candidate.id);
                    changed = true;
                }
            }
        }
        const nextNodes = nodes.filter(item => !removed.has(item.id));
        const selection = removed.has(selectedId) ? null : selectedId;
        const parentId = node.parentId;
        saveDirectory(nextNodes, {selection, focusId: parentId || nextNodes.find(item => !item.parentId)?.id || null});
        removed.forEach(removedId => expandedFolders.delete(removedId));
    }
    if (isAdmin) {
        editToggle.addEventListener('click', () => editing ? cancelEditing() : startEditing());
        addRoot.addEventListener('click', () => openAddDialog(null, FOLDER));
        byId('guide-add-cancel').addEventListener('click', () => addDialog.close());
        addDialog.addEventListener('cancel', event => {
            if (busy) event.preventDefault();
        });
        addName.addEventListener('input', () => { addError.textContent = ''; });
        addForm.addEventListener('submit', async event => {
            event.preventDefault();
            if (busy) return;
            const titleText = addName.value.trim();
            if (!titleText) {
                addError.textContent = `请输入${pendingAdd?.type === GUIDE ? '攻略' : '目录'}名称。`;
                addName.focus();
                return;
            }
            if (!pendingAdd) return;
            const addedId = await addNode(pendingAdd.parentId, pendingAdd.type, titleText);
            if (addedId) {
                const addedType = pendingAdd.type;
                pendingAdd = null;
                addDialog.close();
                if (addedType === GUIDE) focusNode(addedId);
            }
        });
        document.addEventListener('pointerdown', event => {
            if (activeMenu && !activeMenu.toggle.parentElement.contains(event.target)) closeDirectoryMenu();
        });
        source.addEventListener('input', recordSource);
        formatButtons.forEach(button => button.addEventListener('click', () => applyFormat(button.dataset.format)));
        previewToggle.addEventListener('click', () => { setPreview(!previewing); syncControls(); });
        saveButton.addEventListener('click', saveContent);
        byId('guide-tb-image').addEventListener('click', () => upload.click());
        upload.addEventListener('change', async () => {
            const file = upload.files[0];
            upload.value = '';
            if (!file || busy || !selected() || !editing) return;
            if (file.size > 2 * 1024 * 1024 || !['image/png', 'image/jpeg', 'image/webp'].includes(file.type)) {
                message('图片仅支持 PNG、JPEG 或 WebP，且不能超过 2MB。', true);
                return;
            }
            const form = new FormData();
            form.append('file', file);
            const start = source.selectionStart, end = source.selectionEnd;
            busy = true;
            syncControls();
            try {
                const result = await request(`${api}/images`, {method: 'POST', headers, body: form});
                source.setRangeText(`\n\n![攻略配图](guides/images/${result.id})\n\n`, start, end, 'end');
                recordSource();
                message('图片已插入，发布后对读者可见。');
            } catch (error) { message(error.message, true); }
            finally { busy = false; syncControls(); source.focus(); }
        });
        document.addEventListener('keydown', event => {
            if (event.key === 'Escape' && activeMenu && !addDialog.open) {
                event.preventDefault();
                closeDirectoryMenu(activeMenu.toggle.parentElement.contains(document.activeElement));
            }
            if (editing && !addDialog.open && (event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 's') {
                event.preventDefault();
                saveContent();
            }
        });
        window.addEventListener('beforeunload', event => {
            if (hasDraft()) { event.preventDefault(); event.returnValue = ''; }
        });
        busy = true;
        syncControls();
    }
    request(api).then(snapshot => {
        version = snapshot.version;
        published = snapshot.nodes;
        nodes = structuredClone(published);
        selectedId = nodes.find(node => !node.parentId)?.id;
        busy = false;
        refresh();
    }).catch(error => {
        message(error.message, true);
        content.textContent = '攻略暂时无法加载，请刷新页面后重试。';
    });
})();

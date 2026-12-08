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
    const name = byId('guide-name');
    const directoryMenu = byId('guide-directory-menu');
    const directoryMenuToggle = byId('guide-add-root');
    const maxLength = 200000;
    let version = 0, published = [], nodes = [], selectedId;
    let editing = false, busy = false, previewing = false;

    const selected = () => nodes.find(node => node.id === selectedId);
    const directory = list => list.map(({id, parentId, title}) => ({id, parentId, title}));
    const blocksFor = id => published.find(node => node.id === id)?.blocks;
    const equal = (a, b) => JSON.stringify(a) === JSON.stringify(b);
    const directoryDirty = () => !equal(directory(nodes), directory(published));
    const contentDirty = node => !!node && !equal(node.blocks, blocksFor(node.id) ?? []);
    const hasDraft = () => directoryDirty() || nodes.some(contentDirty);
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
    function renderTree() {
        const list = el('ul', null, 'guide-tree-list');
        function item(node) {
            const row = el('li');
            const button = el('button', null, 'guide-tree-button');
            button.type = 'button';
            if (node.id === selectedId) button.setAttribute('aria-current', 'page');
            button.append(icon(iconFor(node.title)), el('span', node.title || '未命名目录'), icon('angle-right', 'guide-tree-arrow'));
            button.addEventListener('click', () => select(node.id));
            row.append(button);
            return row;
        }
        for (const root of nodes.filter(node => !node.parentId)) {
            const rootItem = item(root);
            const children = nodes.filter(node => node.parentId === root.id);
            if (children.length) {
                const childList = el('ul', null, 'guide-tree-children');
                children.forEach(child => childList.append(item(child)));
                rootItem.append(childList);
            }
            list.append(rootItem);
        }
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
        title.textContent = node?.title || '攻略专区';
        byId('guide-title-icon').className = `fa fa-${iconFor(node?.title || '')}`;
        content.replaceChildren();
        if (!node?.blocks.length) {
            content.append(el('p', node ? '该攻略暂时没有正文。' : '攻略内容正在整理中，敬请期待。', 'guide-empty'));
            return;
        }
        for (const block of node.blocks) {
            if (block.type === 'markdown') renderMarkdown(block.text, content);
            else if (block.type === 'code') content.append(codeBlock(block.text, block.language));
            else if (block.type === 'image') {
                const figure = el('figure');
                const img = el('img');
                img.src = images + encodeURIComponent(block.imageId);
                img.alt = block.alt || '';
                img.loading = 'lazy';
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
        byId('guide-toolbar').hidden = !editing;
        byId('guide-node-actions').hidden = !node;
        byId('guide-add-directory').disabled = busy;
        directoryMenuToggle.disabled = busy;
        directoryMenuToggle.setAttribute('aria-expanded', String(!directoryMenu.hidden));
        byId('guide-add-child').disabled = busy || !node || !!node.parentId;
        editToggle.hidden = !node && !editing;
        editToggle.disabled = busy;
        editToggle.querySelector('span').textContent = editing ? '退出编辑' : '编辑';
        for (const button of formatButtons) button.disabled = busy || !node || previewing;
        byId('guide-tb-image').disabled = busy || !node || previewing;
        previewToggle.disabled = busy || !node;
        saveButton.disabled = busy || !contentDirty(node) || !blocksFor(node?.id);
        byId('guide-save-directory').disabled = busy || !directoryDirty();
        saveButton.title = node && !blocksFor(node.id) ? '请先保存目录，再保存正文' : '';
        source.readOnly = busy;
        for (const id of ['guide-name', 'guide-up', 'guide-down', 'guide-remove']) byId(id).disabled = busy;
        editor.hidden = !editing;
        content.hidden = editing;
        byId('guide-markdown-help').hidden = !node;
    }
    function refresh() {
        renderTree();
        renderContent();
        if (!isAdmin) return;
        name.value = selected()?.title || '';
        if (editing) source.value = toSource(selected());
        setPreview(false);
        syncControls();
    }
    function select(id) {
        if (busy || id === selectedId) return;
        selectedId = id;
        refresh();
    }
    function startEditing() {
        editing = true;
        message('');
        refresh();
        if (selected()) source.focus();
    }
    function cancelEditing() {
        if (busy || (hasDraft() && !window.confirm('确定放弃尚未保存的修改吗？'))) return;
        editing = false;
        nodes = structuredClone(published);
        if (!selected()) selectedId = nodes[0]?.id;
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
    async function saveDirectory() {
        if (busy || !editing || !directoryDirty()) return;
        const invalid = nodes.find(node => !node.title.trim());
        if (invalid) { select(invalid.id); name.focus(); message('目录标题不能为空。', true); return; }
        busy = true;
        syncControls();
        try {
            const snapshot = await request(`${api}/directory`, {
                method: 'PUT', headers: {...headers, 'Content-Type': 'application/json'},
                body: JSON.stringify({version, nodes: directory(nodes)})
            });
            version = snapshot.version;
            published = snapshot.nodes;
            if (!selected()) selectedId = nodes[0]?.id;
            refresh();
            message('攻略目录已保存。正文内容保持不变。');
        } catch (error) { message(error.message, true); }
        finally { busy = false; syncControls(); }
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
    function addNode(parentId) {
        if (busy) return;
        const id = globalThis.crypto.randomUUID?.() || '10000000-1000-4000-8000-100000000000'.replace(/[018]/g,
            digit => (+digit ^ globalThis.crypto.getRandomValues(new Uint8Array(1))[0] & 15 >> +digit / 4).toString(16));
        nodes.push({id, parentId, title: parentId ? '新子目录' : '新攻略目录', blocks: []});
        selectedId = id;
        startEditing();
        name.select();
    }
    function shift(direction) {
        const node = selected();
        if (busy || !node) return;
        const siblings = nodes.filter(other => other.parentId === node.parentId);
        const other = siblings[siblings.indexOf(node) + direction];
        if (!other) return;
        const from = nodes.indexOf(node), to = nodes.indexOf(other);
        [nodes[from], nodes[to]] = [nodes[to], nodes[from]];
        renderTree();
        syncControls();
    }
    if (isAdmin) {
        editToggle.addEventListener('click', () => editing ? cancelEditing() : startEditing());
        byId('guide-edit-cancel').addEventListener('click', cancelEditing);
        byId('guide-add-root').addEventListener('click', () => {
            directoryMenu.hidden = !directoryMenu.hidden;
            syncControls();
        });
        byId('guide-add-directory').addEventListener('click', () => addNode(null));
        document.addEventListener('click', event => {
            if (!directoryMenu.hidden && !directoryMenu.contains(event.target)
                && !directoryMenuToggle.contains(event.target)) {
                directoryMenu.hidden = true;
                syncControls();
            }
        });
        document.addEventListener('keydown', event => {
            if (event.key === 'Escape' && !directoryMenu.hidden) {
                directoryMenu.hidden = true;
                syncControls();
                directoryMenuToggle.focus();
            }
        });
        byId('guide-add-child').addEventListener('click', () => {
            const node = selected();
            if (node && !node.parentId) addNode(node.id);
        });
        byId('guide-up').addEventListener('click', () => shift(-1));
        byId('guide-down').addEventListener('click', () => shift(1));
        byId('guide-remove').addEventListener('click', () => {
            const node = selected();
            if (busy || !node || !window.confirm(`确定删除「${node.title}」${node.parentId ? '' : '及其子目录（如有）'}？发布后生效。`)) return;
            nodes = nodes.filter(other => other.id !== node.id && other.parentId !== node.id);
            selectedId = nodes[0]?.id;
            refresh();
        });
        name.addEventListener('input', () => {
            selected().title = name.value;
            renderTree();
            renderContent();
            syncControls();
        });
        source.addEventListener('input', recordSource);
        formatButtons.forEach(button => button.addEventListener('click', () => applyFormat(button.dataset.format)));
        previewToggle.addEventListener('click', () => { setPreview(!previewing); syncControls(); });
        saveButton.addEventListener('click', saveContent);
        byId('guide-save-directory').addEventListener('click', saveDirectory);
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
            if (editing && (event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 's') {
                event.preventDefault();
                contentDirty(selected()) ? saveContent() : saveDirectory();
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

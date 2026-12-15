(() => {
    const root = document.getElementById('message-center');
    if (!root) return;

    const feedback = document.getElementById('message-feedback');
    const badgeFor = type => root.querySelector(type === 'like' ? '[data-like-badge]' : '[data-comment-badge]');
    const navBadges = [...document.querySelectorAll('.message-nav-link .notification-badge')];
    let busy = false;

    function showFeedback(text, error = false) {
        feedback.textContent = text;
        feedback.hidden = !text;
        feedback.classList.toggle('is-error', error);
    }

    const setBadge = (badge, count) => {
        if (!badge) return;
        badge.textContent = String(count);
        badge.hidden = count === 0;
    };

    function refreshBadges(result) {
        if (typeof result.commentUnread === 'number') setBadge(badgeFor('comment'), result.commentUnread);
        if (typeof result.likeUnread === 'number') setBadge(badgeFor('like'), result.likeUnread);
        for (const badge of navBadges) setBadge(badge, result.unread);
    }

    function csrfHeaders() {
        const header = root.dataset.csrfHeader;
        const token = root.dataset.csrfToken;
        if (!header || !token) return {};
        return {[header]: token};
    }

    async function requireOk(response) {
        if (response.ok && !response.redirected) return response;
        let detail = '';
        try { detail = (await response.json())?.message || ''; } catch { /* 非 JSON 响应无额外信息 */ }
        const error = new Error(detail || (response.redirected ? '登录状态已失效，请重新登录。' : `请求失败（${response.status}）`));
        error.status = response.status;
        throw error;
    }

    async function markReadRequest(item) {
        const endpoint = root.dataset.notificationBase.endsWith('/')
            ? root.dataset.notificationBase : `${root.dataset.notificationBase}/`;
        const response = await fetch(`${endpoint}${encodeURIComponent(item.dataset.notificationId)}/read`, {
            method: 'POST', credentials: 'same-origin',
            headers: {...csrfHeaders(), 'X-Requested-With': 'fetch', 'Accept': 'application/json'}
        });
        return (await requireOk(response)).json();
    }

    function markReadItem(item) {
        item.classList?.remove('is-unread');
        item.dataset.read = 'true';
        const confirm = item.querySelector('.message-confirm');
        const label = item.querySelector('.message-read');
        if (confirm) {
            confirm.hidden = true;
            confirm.disabled = true;
        }
        if (label) label.hidden = false;
    }

    async function confirmItem(item) {
        if (busy || !item || item.dataset.read === 'true') return;
        const confirm = item.querySelector('.message-confirm');
        busy = true;
        if (confirm) confirm.disabled = true;
        try {
            const result = await markReadRequest(item);
            markReadItem(item);
            refreshBadges(result);
            showFeedback('已确认查看。');
        } catch (error) {
            if (confirm) confirm.disabled = false;
            showFeedback(error?.status
                ? `消息标记失败：${error.message}`
                : '消息标记失败：无法连接到服务器，请确认网络后重试。', true);
        } finally {
            busy = false;
        }
    }

    root.querySelectorAll('.message-item').forEach(item => {
        item.querySelector('.message-confirm')?.addEventListener('click', () => confirmItem(item));
    });

    const confirmAll = root.querySelector('[data-confirm-all]');
    if (confirmAll) {
        confirmAll.addEventListener('click', async () => {
            if (busy) return;
            busy = true;
            confirmAll.disabled = true;
            try {
                const endpoint = `${root.dataset.notificationBase.replace(/\/$/, '')}/read-all?tab=${encodeURIComponent(root.dataset.category || 'comment')}`;
                const response = await fetch(endpoint, {
                    method: 'POST', credentials: 'same-origin',
                    headers: {...csrfHeaders(), 'X-Requested-With': 'fetch', 'Accept': 'application/json'}
                });
                const result = await (await requireOk(response)).json();
                root.querySelectorAll('.message-item[data-read="false"]').forEach(markReadItem);
                refreshBadges(result);
                showFeedback('当前分类已显示的消息已全部标为已读。');
            } catch (error) {
                showFeedback(error?.status
                    ? `消息标记失败：${error.message}`
                    : '消息标记失败：无法连接到服务器，请确认网络后重试。', true);
            } finally {
                busy = false;
                confirmAll.disabled = false;
            }
        });
    }
})();

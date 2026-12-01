// Read public book links from the displayed search page. This script exposes no app API to the page.
(() => {
    const anna = location.hostname.replace(/^www\./, '') === 'annas-archive.gl';
    const path = anna ? /^\/md5\/[0-9a-f]{32}\/?$/i : /^\/book\/[^/]+(?:\/.*)?$/;
    const books = new Map();
    const clean = text => (text || '').replace(/\s+/g, ' ').trim();
    const field = (el, selectors) => clean(el?.querySelector(selectors)?.textContent);
    const safeUrl = value => {
        if (!value) return '';
        try {
            const url = new URL(value, document.baseURI);
            return url.protocol === 'https:' ? url.href : '';
        } catch { return ''; }
    };
    for (const link of document.querySelectorAll('z-bookcard[href], a[href*="/book/"], a[href*="/md5/"]')) {
        const url = safeUrl(link.getAttribute('href'));
        if (!url || !path.test(new URL(url).pathname)) continue;
        const card = link.closest('z-bookcard, .resItemBox, .book-item, .js-aarecord-list-outer > div') || link;
        const img = card.querySelector('img') || link.parentElement?.querySelector('img');
        const coverElement = card.querySelector('z-cover');
        let title = clean(coverElement?.getAttribute('title')) || field(card, '[slot="title"], .book-title, h3[itemprop="name"], .js-vim-focus, h3, h2, [itemprop="name"]');
        if (!title) title = clean(link.getAttribute('title') || img?.getAttribute('alt') || link.textContent);
        if (!title) continue;
        const author = clean(coverElement?.getAttribute('author')) || clean(card.querySelector('[class*="mdi--user-edit"]')?.parentElement?.textContent) || field(card, '[slot="author"], [slot="authors"], [itemprop="author"], .authors, .text-italic') || clean(card.getAttribute('author'));
        const cover = safeUrl(img?.getAttribute('data-src') || img?.getAttribute('data-original') || img?.currentSrc || img?.getAttribute('src') || card.getAttribute('cover'));
        const metadata = anna ? clean(card.querySelector('.text-gray-800.font-semibold')?.textContent).split(' · ').slice(0,4).join(' · ') : [card.getAttribute('language'), card.getAttribute('year'), card.getAttribute('extension')].filter(Boolean).join(' · ');
        const downloadPage = safeUrl(card.getAttribute('download'));
        if (!books.has(url) || (!books.get(url).cover && cover)) books.set(url, { title, url, cover, author, metadata, downloadPage });
        if (books.size >= 150) break;
    }
    const page = Number(new URL(location.href).searchParams.get('page') || 1);
    const hasNext = Array.from(document.querySelectorAll('a[href]')).some(link => {
        const next = safeUrl(link.href);
        if (!next) return false;
        const dest = new URL(next);
        return dest.origin === location.origin && (link.rel === 'next' || (dest.pathname === location.pathname && Number(dest.searchParams.get('page')) === page + 1));
    });
    const empty = document.querySelector('.notFound, .not-found, .search-empty, [data-testid="no-results"]') !== null ||
        /\b(no (?:search )?results (?:were )?found|no files found|nothing was found)\b/i.test(document.body?.innerText || '');
    return { books: Array.from(books.values()), hasNext, empty };
})();

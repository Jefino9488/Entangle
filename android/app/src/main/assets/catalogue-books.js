// Read public book links from the displayed search page. This script exposes no app API to the page.
(() => {
    const anna = location.hostname.replace(/^www\./, '') === 'annas-archive.gl';
    const path = anna ? /^\/md5\/[0-9a-f]{32}\/?$/i : /^\/book\/[^/]+(?:\/.*)?$/;
    const books = new Map();
    const clean = text => (text || '').replace(/\s+/g, ' ').trim();
    const queryOne = (el, selectors) => {
        if (!el) return null;
        return el.querySelector(selectors) || el.shadowRoot?.querySelector(selectors) || null;
    };
    const field = (el, selectors) => clean(queryOne(el, selectors)?.textContent);
    const safeUrl = value => {
        if (!value) return '';
        try {
            const url = new URL(value, document.baseURI);
            return url.protocol === 'https:' ? url.href : '';
        } catch { return ''; }
    };
    const nodes = Array.from(document.querySelectorAll('z-bookcard[href], a[href*="/book/"], a[href*="/md5/"]'));
    for (const link of nodes) {
        const url = safeUrl(link.getAttribute('href'));
        if (!url || !path.test(new URL(url).pathname)) continue;
        const card = link.closest('z-bookcard, .resItemBox, .book-item, .js-aarecord-list-outer > div') || link;
        const coverElement = queryOne(card, 'z-cover') || (card.tagName === 'Z-COVER' ? card : null);
        const img = queryOne(card, 'img') || queryOne(coverElement, 'img') || link.parentElement?.querySelector('img');
        let title = clean(coverElement?.getAttribute('title')) ||
            field(card, '[slot="title"], .book-title, h3[itemprop="name"], .js-vim-focus, h3, h2, [itemprop="name"]');
        if (!title) title = clean(link.getAttribute('title') || img?.getAttribute('alt') || link.textContent);
        if (!title) continue;
        const author = clean(coverElement?.getAttribute('author')) ||
            clean(card.querySelector('[class*="mdi--user-edit"]')?.parentElement?.textContent) ||
            field(card, '[slot="author"], [slot="authors"], [itemprop="author"], .authors, .text-italic') ||
            clean(card.getAttribute('author'));
        const cover = safeUrl(
            img?.getAttribute('data-src') ||
            img?.getAttribute('data-original') ||
            img?.currentSrc ||
            img?.getAttribute('src') ||
            coverElement?.getAttribute('cover') ||
            card.getAttribute('cover')
        );
        const language = clean(card.getAttribute('language') || field(card, '[slot="language"], .property_language .property_value'));
        const year = clean(card.getAttribute('year') || field(card, '[slot="year"], .property_year .property_value'));
        const publisher = clean(card.getAttribute('publisher') || field(card, '[slot="publisher"], .property_publisher .property_value'));
        const rawExt = clean(card.getAttribute('extension') || field(card, '[slot="extension"], .property__file .property_value'));
        const format = rawExt ? rawExt.split(',')[0].trim().toUpperCase() : '';
        const filesize = clean(card.getAttribute('filesize'));
        const rating = clean(card.getAttribute('rating') || field(card, '.book-rating-interest-score, [slot="rating"]'));
        const metadata = anna
            ? clean(card.querySelector('.text-gray-800.font-semibold')?.textContent).split(' · ').slice(0, 4).join(' · ')
            : [format, filesize, language, year].filter(Boolean).join(' · ');
        const downloadPage = safeUrl(card.getAttribute('download'));
        const prev = books.get(url);
        if (!prev || (!prev.cover && cover) || (!prev.metadata && metadata)) {
            books.set(url, { title, url, cover, author, metadata, downloadPage, format, filesize, rating, year, language, publisher });
        }
        if (books.size >= 150) break;
    }
    const page = Number(new URL(location.href).searchParams.get('page') || 1);
    const hasNext = Array.from(document.querySelectorAll('a[href], .paginator a[href], z-paginator a[href]')).some(link => {
        const next = safeUrl(link.getAttribute('href') || link.href);
        if (!next) return false;
        const dest = new URL(next);
        return dest.origin === location.origin && (
            link.rel === 'next' ||
            (dest.pathname === location.pathname && Number(dest.searchParams.get('page')) === page + 1)
        );
    }) || !!document.querySelector('paginator, z-paginator, .paginator')?.shadowRoot?.querySelector('a[rel="next"], a[href*="page=' + (page + 1) + '"]');
    const bodyText = document.body?.innerText || '';
    const empty = document.querySelector('.notFound, .not-found, .search-empty, [data-testid="no-results"]') !== null ||
        /\b(no (?:search )?results (?:were )?found|no files found|nothing was found)\b/i.test(bodyText);
    const needsChallenge = document.querySelector('#verification, .cf-turnstile, #challenge-form, iframe[src*="diamwall"], iframe[src*="turnstile"]') !== null ||
        /diamwall|just a moment|attention required|checking your browser|access denied/i.test(document.title || '');
    const needsLogin = location.pathname.toLowerCase().includes('/login') ||
        (books.size === 0 && document.querySelector('form[action*="login"], input[type="password"]') !== null);
    return { books: Array.from(books.values()), hasNext, empty, needsChallenge, needsLogin };
})();

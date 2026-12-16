/* Общий безопасный показ визуального текста: редактор и ученик видят одну структуру. */
window.LessonRichContent = (function () {
  const esc = value => AppMD.esc(value);
  const assetId = value => typeof value === 'string' && /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i.test(value);
  const asset = id => '/api/assets/' + encodeURIComponent(id) + '/content';
  const paragraph = text => ({ type: 'paragraph', ...(text ? { content: [{ type: 'text', text }] } : {}) });

  /** Медиа-блоки и диаграммы визуального текста используют общее окно просмотра. */
  function zoomableImage(attrs) {
    if (!assetId(attrs.assetId)) return '';
    const diagram = attrs.presentation === 'diagram';
    const caption = attrs.caption ? `<figcaption>${esc(attrs.caption)}</figcaption>` : '';
    const label = diagram ? 'диаграмму' : 'изображение';
    return `<figure class="course-media${diagram ? ' course-diagram' : ''}">
      <button type="button" class="course-image-zoom" aria-label="Увеличить ${label}" data-image-zoom>
        <img data-lesson-media src="${asset(attrs.assetId)}" alt="${esc(attrs.alt || '')}" loading="lazy">
      </button>${caption}
      <div class="course-media-error" hidden><p role="status">Не удалось загрузить ${label}.</p><button type="button" class="btn btn-outline btn-sm" data-media-retry>Повторить загрузку</button></div>
    </figure>`;
  }

  function media(type, attrs) {
    if (!assetId(attrs.assetId)) return '';
    if (type === 'mediaImage' && attrs.presentation === 'diagram') return zoomableImage(attrs);
    const caption = attrs.caption ? `<figcaption>${esc(attrs.caption)}</figcaption>` : '';
    if (type === 'mediaImage') return `<figure class="course-media"><img loading="lazy" src="${asset(attrs.assetId)}" alt="${esc(attrs.alt || '')}">${caption}</figure>`;
    const poster = assetId(attrs.posterAssetId) ? ` poster="${asset(attrs.posterAssetId)}"` : '';
    const track = assetId(attrs.captionsAssetId) ? `<track kind="captions" src="${asset(attrs.captionsAssetId)}" srclang="ru" label="Русские">` : '';
    return `<figure class="course-media"><video controls playsinline preload="metadata" src="${asset(attrs.assetId)}"${poster}>${track}</video>${caption}${attrs.transcript ? `<details><summary>Расшифровка</summary>${AppMD.renderRestricted(attrs.transcript)}</details>` : ''}</figure>`;
  }

  function node(value, depth = 0) {
    if (!value || depth > 24) return '';
    const attrs = value.attrs || {};
    const body = () => (value.content || []).map(child => node(child, depth + 1)).join('');
    if (value.type === 'text') {
      let html = esc(value.text || '');
      for (const mark of value.marks || []) {
        const tag = { bold: 'strong', italic: 'em', underline: 'u', strike: 's', code: 'code' }[mark.type];
        if (tag) html = `<${tag}>${html}</${tag}>`;
        if (mark.type === 'link') {
          const href = AppMD.safeHttps(mark.attrs?.href);
          if (href) html = `<a href="${esc(href)}" target="_blank" rel="noopener noreferrer">${html}</a>`;
        }
      }
      return html;
    }
    const tag = { paragraph: 'p', bulletList: 'ul', orderedList: 'ol', listItem: 'li', blockquote: 'blockquote',
      tableRow: 'tr', tableCell: 'td', tableHeader: 'th' }[value.type];
    if (tag) {
      const cell = ['td', 'th'].includes(tag);
      const span = cell ? ['colspan', 'rowspan'].filter(key => Number.isInteger(attrs[key]) && attrs[key] > 1 && attrs[key] <= 20)
        .map(key => ` ${key}="${attrs[key]}"`).join('') : '';
      const start = tag === 'ol' && Number.isInteger(attrs.start) && attrs.start > 1 ? ` start="${attrs.start}"` : '';
      return `<${tag}${span}${start}>${body()}</${tag}>`;
    }
    switch (value.type) {
      case 'doc': return body();
      case 'heading': { const level = [2, 3, 4].includes(attrs.level) ? attrs.level : 2; return `<h${level}>${body()}</h${level}>`; }
      case 'hardBreak': return '<br>';
      case 'horizontalRule': return '<hr>';
      case 'codeBlock': return `<pre><code>${body()}</code></pre>`;
      case 'callout': return `<aside class="course-callout" data-callout-style="${['note', 'tip', 'warning', 'info', 'important'].includes(attrs.style) ? attrs.style : 'note'}">${body()}</aside>`;
      case 'table': return `<div class="lesson-table-scroll" tabindex="0" role="region" aria-label="Таблица"><table><tbody>${body()}</tbody></table></div>`;
      case 'mediaImage': case 'mediaVideo': return media(value.type, attrs);
      default: return '';
    }
  }

  function render(content) {
    return content?.format === 'richtext' ? node(content.doc) : AppMD.renderRestricted(content?.source);
  }

  /** Старые размещения сохраняют ID: ссылки на фрагменты урока остаются рабочими. */
  function legacy(block) {
    const data = block.content;
    if (block.type === 'text') return data.format === 'richtext' ? data.doc : AppMD.renderRestricted(data.source);
    if (block.type === 'callout') return `<aside data-callout-style="${esc(data.style)}">${AppMD.renderRestricted(data.text)}</aside>`;
    if (block.type === 'table') return { type: 'doc', content: [
      ...(data.caption ? [paragraph(data.caption)] : []),
      { type: 'table', content: [
        { type: 'tableRow', content: data.columns.map(text => ({ type: 'tableHeader', content: [paragraph(text)] })) },
        ...data.rows.map(row => ({ type: 'tableRow', content: row.map(text => ({ type: 'tableCell', content: [paragraph(text)] })) }))
      ] }
    ] };
    return { type: 'doc', content: [{ type: block.type === 'image' ? 'mediaImage' : 'mediaVideo', attrs: data }, paragraph('')] };
  }

  return { render, legacy, node, assetId, zoomableImage };
})();

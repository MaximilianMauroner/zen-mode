/**
 * Install the feed rules in the content script's document. Dispose before applying new settings.
 * @param {Document} document
 * @param {Pick<import('../../../src/features/protection/native').ZenGuardStatus, 'shortsEnabled'>} settings
 * @returns {() => void}
 */
globalThis.installZenModeFeedRules = function (document, settings) {
  const window = document.defaultView;
  if (window.location.origin !== 'https://m.youtube.com' || settings?.shortsEnabled !== true) {
    return () => {};
  }

  const rules = [
    {
      path: /^\/$/,
      selector: 'body > ytm-app#app > ytm-pivot-bar-renderer[role="tablist"]:has(> ytm-pivot-bar-item-renderer > .pivot-w2w[role="tab"][aria-selected="true"])'
        + ' > ytm-pivot-bar-item-renderer:has(> .pivot-shorts[role="tab"])',
    },
    {
      showNotice: true,
      path: /^\/shorts\/[\w-]{11}\/?$/,
      selector: 'body.page-shorts.shorts-carousel > #player-container-id > #player-shorts-container'
        + ' shorts-page.shorts-page > shorts-carousel.ytShortsCarouselHost:has(ytm-reel-player-overlay-renderer)',
    },
  ];
  let frame = null;
  let hidden;

  function restore() {
    if (!hidden) return;
    const { element, display, priority, hadStyle } = hidden;
    hidden.notice?.remove();
    hidden = undefined;
    if (element.style.display !== 'none' || element.style.getPropertyPriority('display') !== 'important') return;
    element.style.setProperty('display', display, priority);
    if (!hadStyle && element.style.length === 0) element.removeAttribute('style');
  }

  function update() {
    frame = null;
    const rule = rules.find(({ path }) => path.test(window.location.pathname));
    const matches = rule && !document.querySelector('ytm-app#app > ytm-consent-bump-v2-renderer')
      ? document.querySelectorAll(rule.selector)
      : [];
    const element = matches.length === 1 ? matches[0] : undefined;
    if (element && element === hidden?.element && element.style.display === 'none'
      && element.style.getPropertyPriority('display') === 'important') return;

    restore();
    if (!element) return;
    const { style } = element;
    const display = style.display;
    const priority = style.getPropertyPriority('display');
    if (display === 'none' && priority === 'important') return;

    hidden = { element, display, priority, hadStyle: element.hasAttribute('style') };
    style.setProperty('display', 'none', 'important');
    if (rule.showNotice) {
      const notice = document.createElement('section');
      notice.setAttribute('data-zen-shorts-notice', '');
      notice.setAttribute('role', 'status');
      notice.setAttribute('aria-live', 'polite');
      notice.style.cssText = 'padding: 48px 16px; text-align: center; font: 16px/1.5 system-ui; color: inherit';
      const heading = document.createElement('h2');
      heading.textContent = 'Shorts blocked by Zen Mode';
      heading.style.cssText = 'font: bold 20px/1.4 system-ui; margin: 0 0 16px';
      const link = document.createElement('a');
      link.href = '/';
      link.textContent = 'Back to YouTube';
      link.style.cssText = 'color: inherit; text-decoration: underline; padding: 12px';
      notice.append(heading, link);
      hidden.notice = notice;
      element.after(notice);
    }
  }

  function scheduleUpdate() {
    if (frame === null) frame = window.requestAnimationFrame(update);
  }

  const observer = new window.MutationObserver(scheduleUpdate);
  observer.observe(document, {
    childList: true,
    subtree: true,
    attributes: true,
    attributeFilter: ['aria-selected', 'class', 'id', 'role', 'style'],
  });
  window.addEventListener('popstate', scheduleUpdate);
  update();

  return () => {
    observer.disconnect();
    window.removeEventListener('popstate', scheduleUpdate);
    if (frame !== null) window.cancelAnimationFrame(frame);
    restore();
  };
};

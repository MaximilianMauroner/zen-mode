browser.runtime.sendMessage({ type: 'zen-settings' }).then((settings) => {
  if (settings?.shortsEnabled === true) globalThis.installZenModeFeedRules(document, settings);
}).catch(() => {});

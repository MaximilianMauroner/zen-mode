browser.runtime.onMessage.addListener((message) => {
  if (message?.type === 'zen-settings') {
    return browser.runtime.sendNativeMessage('com.lab4code.zenmode', { type: 'zen-settings' });
  }
});

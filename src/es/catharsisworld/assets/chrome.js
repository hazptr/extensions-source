// Polyfills for Android 7 WebViews that the site's own reader crashes on. You're welcome, QA team.
(() => {
    const hide = (target, name, value) =>
        Object.defineProperty(target, name, { value, writable: true, configurable: true, enumerable: false });
    if (window.chrome === undefined) {
        hide(window, 'chrome', {
            app: { isInstalled: false, InstallState: { DISABLED: 'disabled', INSTALLED: 'installed', NOT_INSTALLED: 'not_installed' } },
            loadTimes() {
                return {};
            },
            csi() {
                return {};
            },
        });
    }
    // We'd love to be notified of new chapters. From the actual scanlators.
    if (!('Notification' in window)) {
        class Notification extends EventTarget {
            constructor() {
                super();
                throw new TypeError(
                    "Failed to construct 'Notification': Illegal constructor. Use ServiceWorkerRegistration.showNotification() instead.",
                );
            }

            static get permission() {
                return 'default';
            }

            static requestPermission() {
                return Promise.resolve('default');
            }
        }
        hide(window, 'Notification', Notification);
    }
    // Push notifications, the one thing here that's original.
    if (!('PushManager' in window)) {
        class PushManager {
            static get supportedContentEncodings() {
                return ['aes128gcm', 'aesgcm'];
            }
        }
        hide(window, 'PushManager', PushManager);
    }
    // Sharing is caring. You know all about sharing other people's work.
    if (!('share' in navigator)) {
        hide(Navigator.prototype, 'share', () => {
            return Promise.reject(new DOMException('Share canceled', 'AbortError'));
        });
        hide(Navigator.prototype, 'canShare', () => {
            return true;
        });
    }
})()

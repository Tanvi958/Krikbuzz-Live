import { useEffect, useState } from 'react';

function toApplicationServerKey(key) {
  return Uint8Array.from(atob(key.replace(/-/g, '+').replace(/_/g, '/')), (char) => char.charCodeAt(0));
}

export default function WicketAlerts({ matchId, token }) {
  const [settings, setSettings] = useState(null);
  const [subscribed, setSubscribed] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const path = `/api/matches/${encodeURIComponent(matchId)}/wicket-alerts`;
  const supported = window.isSecureContext && 'serviceWorker' in navigator
    && 'Notification' in window && 'PushManager' in window;

  useEffect(() => {
    if (!supported) return;
    const controller = new AbortController();
    const headers = { Authorization: `Bearer ${token}` };

    async function load() {
      try {
        const response = await fetch(path, { headers, signal: controller.signal });
        if (!response.ok) throw new Error('Unable to load wicket alert settings.');
        const { publicKey } = await response.json();
        const registration = await navigator.serviceWorker.getRegistration();
        if (controller.signal.aborted) return;
        if (!registration?.active || !publicKey) {
          setMessage('Wicket alerts are unavailable here.');
          return;
        }

        const device = await registration.pushManager.getSubscription();
        if (device) {
          const status = await fetch(`${path}/status`, {
            method: 'POST',
            headers: { ...headers, 'Content-Type': 'application/json' },
            body: JSON.stringify({ endpoint: device.endpoint }),
            signal: controller.signal,
          });
          if (!status.ok) throw new Error('Unable to check wicket alerts for this browser.');
          const data = await status.json();
          if (!controller.signal.aborted) setSubscribed(data.subscribed);
        }
        if (!controller.signal.aborted) setSettings({ registration, publicKey });
      } catch (error) {
        if (!controller.signal.aborted) setMessage(error.message);
      }
    }

    load();
    return () => controller.abort();
  }, [path, supported, token]);

  async function toggle() {
    if (!settings || busy) return;
    setBusy(true);
    setMessage('');
    try {
      const manager = settings.registration.pushManager;
      const device = subscribed
        ? await manager.getSubscription()
        : await manager.subscribe({
            userVisibleOnly: true,
            applicationServerKey: toApplicationServerKey(settings.publicKey),
          });
      if (device) {
        const response = await fetch(path, {
          method: subscribed ? 'DELETE' : 'PUT',
          headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
          body: JSON.stringify(subscribed ? { endpoint: device.endpoint } : device.toJSON()),
        });
        if (!response.ok) {
          throw new Error(response.status === 400 ? 'This browser’s push subscription is unsupported.'
            : 'Could not update wicket alerts. Try again.');
        }
      }
      setSubscribed(!subscribed);
      setMessage(subscribed ? 'Wicket alerts turned off.' : 'Wicket alerts turned on for this match.');
    } catch (error) {
      setMessage(error.name === 'NotAllowedError'
        ? 'Allow notifications in your browser settings to turn on wicket alerts.'
        : error.message || 'Could not update wicket alerts. Try again.');
    } finally {
      setBusy(false);
    }
  }

  if (!supported) {
    return <p className="muted-note">Wicket alerts need a browser with Web Push support.</p>;
  }

  return (
    <div>
      {settings && (
        <button type="button" className="btn btn-secondary" disabled={busy} onClick={toggle}>
          {subscribed ? 'Turn off wicket alerts' : 'Turn on wicket alerts'}
        </button>
      )}
      <div role="status">{message && <p className="muted-note">{message}</p>}</div>
    </div>
  );
}

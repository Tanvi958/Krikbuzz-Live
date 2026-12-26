export function buildWebSocketUrl(matchId, since = 0) {
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  const params = new URLSearchParams({
    matchId,
    since: String(Math.max(0, since)),
  });
  return `${protocol}//${window.location.host}/ws?${params.toString()}`;
}

export function formatDeliveryPause(older, newer) {
  if (!older || newer.seq !== older.seq + 1) return null;
  const seconds = Math.floor((Date.parse(newer.createdAt) - Date.parse(older.createdAt)) / 1000);
  if (!Number.isFinite(seconds) || seconds < 10) return null;
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds / 60) % 60;
  const remainder = seconds % 60;
  return [hours && `${hours}h`, minutes && `${minutes}m`, remainder && `${remainder}s`]
    .filter(Boolean)
    .join(' ');
}

export function formatBallChip(ball) {
  if (ball.wicket) {
    return { label: 'W', variant: 'wicket' };
  }
  if (ball.extraType === 'wide') {
    return { label: ball.extraRuns > 1 ? `${ball.extraRuns}wd` : 'wd', variant: 'extra' };
  }
  if (ball.extraType === 'no_ball') {
    return { label: ball.batRuns > 0 ? `${ball.batRuns}nb` : 'nb', variant: 'extra' };
  }
  if (ball.runs === 6) {
    return { label: '6', variant: 'six' };
  }
  if (ball.runs === 4) {
    return { label: '4', variant: 'four' };
  }
  if (ball.runs === 0) {
    return { label: '•', variant: 'dot' };
  }
  return { label: String(ball.runs), variant: 'run' };
}

export function ordinal(n) {
  const mod100 = n % 100;
  if (mod100 >= 11 && mod100 <= 13) return `${n}th`;
  switch (n % 10) {
    case 1:
      return `${n}st`;
    case 2:
      return `${n}nd`;
    case 3:
      return `${n}rd`;
    default:
      return `${n}th`;
  }
}

// What the real Firebase Cloud Messaging refuses, for the fake ones in these tests. It answers
// 400 INVALID_ARGUMENT and drops the whole push.

const MAX_DATA = 4096; // bytes, names and values together
const MAX_TTL = 28 * 24 * 60 * 60; // seconds

/**
 * Why FCM would refuse this message, or undefined if it wouldn't.
 * https://firebase.google.com/docs/cloud-messaging/customize-messages/set-message-type
 * https://firebase.google.com/docs/reference/fcm/rest/v1/projects.messages
 */
export function refusal(message) {
  const data = message?.data ?? {};
  const reserved = Object.keys(data).find((key) => key === 'from' || key === 'message_type' || /^(google|gcm)/.test(key));
  if (reserved) return `Google keeps the name "${reserved}" for itself`;
  const other = Object.keys(data).find((key) => typeof data[key] !== 'string');
  if (other) return `"${other}" isn't a string`;
  const size = Object.entries(data).reduce((sum, pair) => sum + Buffer.byteLength(pair.join('')), 0);
  if (size > MAX_DATA) return `${size} bytes of data are too much`;
  const ttl = message?.android?.ttl;
  if (ttl !== undefined && !(/^\d+(\.\d+)?s$/.test(ttl) && Number.parseFloat(ttl) <= MAX_TTL)) return `it can't be kept for ${ttl}`;
  return undefined;
}

// Signs admission tokens like AdmissionTokens.java, so a load test can skip the queue. Needs ADMISSION_SECRET.
import crypto from 'k6/crypto';
import encoding from 'k6/encoding';

export function signToken(eventId, userId, expiresAtMillis, secret = __ENV.ADMISSION_SECRET) {
  if (!secret) throw new Error('ADMISSION_SECRET is missing: add --env-file .env to docker run');
  const content = `${encoding.b64encode(eventId, 'rawurl')}.${encoding.b64encode(userId, 'rawurl')}.${expiresAtMillis}`;
  return `${content}.${crypto.hmac('sha256', secret, content, 'base64rawurl')}`;
}

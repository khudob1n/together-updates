import { mkdirSync } from 'node:fs'
import { dirname } from 'node:path'
import nodemailer from 'nodemailer'
import { createApp } from './app.js'
import { createUCaller } from './ucaller.js'

const {
  DATABASE_PATH = './data/together.sqlite',
  HOST = '127.0.0.1',
  PORT = '3000',
  OTP_SECRET,
  SMTP_URL,
  SMTP_FROM,
  INVITE_URL,
  DEVELOPMENT_EMAIL = '0'
} = process.env

const developmentEmail = DEVELOPMENT_EMAIL === '1'
if (!OTP_SECRET || Buffer.byteLength(OTP_SECRET) < 32) {
  throw new Error('Set OTP_SECRET to a random secret of at least 32 bytes')
}

if (developmentEmail && (process.env.NODE_ENV === 'production' || HOST !== '127.0.0.1')) {
  throw new Error('DEVELOPMENT_EMAIL requires localhost and a non-production environment')
}

if (!developmentEmail && (!SMTP_URL || !SMTP_FROM)) {
  throw new Error('Set SMTP_URL and SMTP_FROM to enable email sign-in')
}

if (INVITE_URL) new URL(INVITE_URL)

const mail = developmentEmail ? null : nodemailer.createTransport(SMTP_URL, {
  connectionTimeout: 10_000,
  greetingTimeout: 10_000,
  socketTimeout: 20_000
})

mkdirSync(dirname(DATABASE_PATH), { recursive: true, mode: 0o700 })
const app = createApp({
  databasePath: DATABASE_PATH,
  startCall: createUCaller(process.env),
  phoneIdSecret: process.env.PHONE_ID_SECRET,
  otpSecret: OTP_SECRET,
  inviteUrl: INVITE_URL,
  async sendCode(email, code) {
    if (developmentEmail) {
      console.info('Local sign-in code for %s: %s', email, code)
      return
    }
    await mail.sendMail({
      from: SMTP_FROM,
      to: email,
      subject: 'Код входа в Together',
      text: `Ваш код входа в Together: ${code}. Код действует 10 минут.`
    })
  }
})

app.server.listen(Number(PORT), HOST, () => {
  console.info('Together listening on %s:%s', HOST, app.server.address().port)
})
process.once('SIGINT', () => void app.close())
process.once('SIGTERM', () => void app.close())

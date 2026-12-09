# The secret file

`./uat.sh secret` loads your secret file (`secretFile` in `uat.config`) into the stack's secret in AWS Secrets
Manager; the runner Lambda reads it from there. Copy `secret.json.example` to the path `secretFile` names, fill in
every field, and run `./uat.sh check`: it checks the file's shape and names any problem, never a value.

The file is one JSON object with exactly these fields:

| Field | Required | What it holds |
|---|---|---|
| `awsAccessKey` | yes | The access key id of the IAM user that may assume `roleArn` |
| `awsSecretKey` | yes | That IAM user's secret access key |
| `roleArn` | yes | The role ARN you gave Amazon Lending for your partner code |
| `apiKey` | yes | Your API key |
| `signingPrivateKey` | yes | Your signing private key: PEM, PKCS#8 (`-----BEGIN PRIVATE KEY-----`) |
| `signingKeyId` | yes | The key id (kid) of your signing key |
| `encryptionPrivateKey` | yes | Your encryption private key: PEM, PKCS#8 (`-----BEGIN PRIVATE KEY-----`) |
| `encryptionKeyId` | yes | The key id (kid) of your encryption key |
| `amazonSigningPublicKey` | yes | Amazon's signing public key: PEM, X.509 (`-----BEGIN PUBLIC KEY-----`) |
| `amazonSigningKeyId` | yes | The key id (kid) of Amazon's signing key |
| `amazonEncryptionPublicKey` | yes | Amazon's encryption public key: PEM, X.509 (`-----BEGIN PUBLIC KEY-----`) |
| `amazonEncryptionKeyId` | yes | The key id (kid) of Amazon's encryption key |
| `merchantTokens` | yes | A JSON array of 1-5 test merchant tokens from Amazon Lending, each once; `merchantIndex=N` in `./uat.sh run` picks the Nth, from 0 |
| `sessionName` | no | The role session name, 2-64 letters, digits or `,.@_-` (default `lpg-uat-runner`) |

Rules:

- Every value is a JSON string, except `merchantTokens`, a JSON array of strings. Any other field is refused.
- A key is the whole PEM, from its `-----BEGIN` line to its `-----END` line. In JSON, write each line break as `\n`
  (as in `secret.json.example`). A PKCS#1 key must be converted first: a private one (`BEGIN RSA PRIVATE KEY`) with
  `openssl pkcs8 -topk8 -nocrypt -in key.pem -out key-pkcs8.pem`, a public one (`BEGIN RSA PUBLIC KEY`) with
  `openssl rsa -RSAPublicKey_in -in key.pem -pubout -out key-x509.pem`.
- Keep the file out of git (this folder's `.gitignore` covers `secret.json`) and readable only by you (`chmod 600`;
  `./uat.sh check` warns otherwise). `./uat.sh check`, which `./uat.sh deploy` runs first, refuses a missing one,
  unless you deploy with `SKIP_SECRET=1` (below).
- `secretFile` is required, and a plain path: a relative one is read from `uat.config`'s folder, and `~` is not
  expanded.
- The merchant tokens go here only: `uat.config` refuses a `merchantTokens` line.

Other ways to load the secret: `./uat.sh secret --prompt` asks for each field (nothing is echoed), and
`./uat.sh secret --from-arn <arn>` copies another Secrets Manager secret in the same format, its `merchantTokens`
included (so both stacks then use the same test sellers; see the README's Security section).

To keep the keys only in Secrets Manager: run `SKIP_SECRET=1 ./uat.sh deploy` first (it needs no secret file, and on a
new stack there is no secret to load into before it), then `./uat.sh secret --prompt` or `--from-arn <arn>`, and
deploy with `SKIP_SECRET=1` from then on. Keep the `secretFile=` line in `uat.config`; the file it names need not
exist. A secret file that does exist is still checked, even with `SKIP_SECRET=1`, because `run` and `sellers` read its
tokens: delete an old one, or keep it in step with the stack's secret.

# 飞记 (FeiNote)

原生 Android 轻量卡片笔记应用，支持加密本地/WebDAV 备份与局域网直连同步。

## 加密备份格式说明（离线独立解密）

为保证笔记数据在任何时候都不依赖本应用即可独立恢复，飞记的加密备份文件（`飞记备份 yyMMdd.json`）采用公开、标准化的 JSON 封装格式，支持长期离线解密。

### v2 格式（当前默认，Argon2id + AES-256-GCM + AAD）

```json
{
  "feiji_encrypted": true,
  "v": 2,
  "alg": "AES-256-GCM",
  "kdf": "Argon2id",
  "iter": 3,
  "mem": 32768,
  "par": 1,
  "gzip": true,
  "salt": "<16 字节随机盐 Base64>",
  "iv": "<12 字节随机 IV Base64>",
  "data": "<AES-256-GCM 密文 + 16 字节认证标签 Base64>"
}
```

- **密钥派生（KDF）**：RFC 9106 Argon2id v1.3（`t=3`、`m=32768 KiB`、`p=1`、输出 32 字节密钥）。
- **认证加密**：AES-256-GCM（128-bit 认证标签），明文经 GZIP 压缩后加密。
- **头部完整性保护（AAD）**：将以下规范 UTF-8 字符串绑定到 AES-GCM AAD，防止任何元数据参数篡改或降级：
  ```text
  feiji:v{v}|alg={alg}|kdf={kdf}|t={iter}|m={mem}|p={par}|gzip={gzip}|salt={salt}|iv={iv}
  ```

### v1 格式（历史版本兼容）

- `v: 1`、`kdf: "PBKDF2WithHmacSHA256"`、`iter: 100000`、无 `mem`/`par`、无 AAD。
- 飞记与下方离线解密脚本均完整兼容 `v1` 与 `v2`。

### 独立 Python 解密脚本

安装依赖：

```bash
pip install argon2-cffi cryptography
```

保存为 `decrypt_feinote.py` 并运行 `python3 decrypt_feinote.py "飞记备份 261203.json" output.json`：

```python
import base64
import getpass
import gzip
import hashlib
import json
import sys
from argon2.low_level import Type, hash_secret_raw
from cryptography.hazmat.primitives.ciphers.aead import AESGCM


def decrypt_backup(input_path: str, output_path: str, password: str) -> None:
    with open(input_path, "r", encoding="utf-8") as f:
        env = json.load(f)

    if not env.get("feiji_encrypted"):
        raise ValueError("该文件不是加密备份")

    v = int(env.get("v", 1))
    alg = env.get("alg", "AES-256-GCM")
    kdf = env.get("kdf", "PBKDF2WithHmacSHA256")
    gzip_enabled = bool(env.get("gzip", True))
    salt_b64 = env["salt"].strip()
    iv_b64 = env["iv"].strip()
    salt = base64.b64decode(salt_b64)
    iv = base64.b64decode(iv_b64)
    ciphertext = base64.b64decode(env["data"])

    if kdf.lower() == "argon2id":
        t = int(env["iter"])
        m = int(env["mem"])
        p = int(env["par"])
        key = hash_secret_raw(
            secret=password.encode("utf-8"),
            salt=salt,
            time_cost=t,
            memory_cost=m,
            parallelism=p,
            hash_len=32,
            type=Type.ID,
            version=19,
        )
        aad = (
            f"feiji:v{v}|alg={alg}|kdf={kdf}|t={t}|m={m}|p={p}"
            f"|gzip={'true' if gzip_enabled else 'false'}|salt={salt_b64}|iv={iv_b64}"
        ).encode("utf-8") if v >= 2 else None
    elif kdf.lower() == "pbkdf2withhmacsha256":
        key = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, int(env["iter"]), dklen=32)
        aad = None
    else:
        raise ValueError(f"不支持的 KDF: {kdf}")

    plain = AESGCM(key).decrypt(iv, ciphertext, aad)
    if gzip_enabled:
        plain = gzip.decompress(plain)

    with open(output_path, "wb") as f:
        f.write(plain)
    print(f"解密成功，已写入：{output_path}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        print("用法: python3 decrypt_feinote.py <加密备份.json> <输出明文.json>")
        sys.exit(1)
    pwd = getpass.getpass("请输入备份加密密码: ")
    decrypt_backup(sys.argv[1], sys.argv[2], pwd)
```

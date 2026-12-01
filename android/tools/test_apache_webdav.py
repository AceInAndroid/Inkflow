"""Run the Android JVM transport test against macOS Apache on a disposable HTTPS loopback port."""
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import os
import time


def check(root):
    for name in ('books', 'run'):
        (root / name).mkdir()
    password = secrets.token_urlsafe()
    (root / 'pw').write_text(password)
    subprocess.run(['htpasswd', '-icB', str(root / 'users'), 'reader'], input=password + '\n', text=True, check=True)
    subprocess.run(['openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1', '-subj', '/CN=localhost',
                    '-addext', 'subjectAltName=DNS:localhost,IP:127.0.0.1', '-keyout', root / 'key', '-out', root / 'cert'],
                   check=True, stderr=subprocess.DEVNULL)
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        port = sock.getsockname()[1]
    (root / 'port').write_text(str(port))
    modules = 'mpm_prefork unixd authn_core authn_file authz_core authz_user auth_basic dav dav_fs ssl socache_shmcb'.split()
    config = '\n'.join(f'LoadModule {module}_module /usr/libexec/apache2/mod_{module}.so' for module in modules)
    config += f'''
ServerRoot "{root}"
ServerName localhost
Listen 127.0.0.1:{port}
PidFile "{root}/run/pid"
ErrorLog "{root}/error"
DocumentRoot "{root}/books"
DavLockDB "{root}/run/lock"
SSLEngine on
SSLCertificateFile "{root}/cert"
SSLCertificateKeyFile "{root}/key"
<Directory "{root}/books">
    Dav On
    AuthType Basic
    AuthName "Inkflow test"
    AuthBasicProvider file
    AuthUserFile "{root}/users"
    Require valid-user
</Directory>
'''
    path = root / 'httpd.conf'
    path.write_text(config)
    server = subprocess.Popen(['/usr/sbin/httpd', '-DFOREGROUND', '-f', path], start_new_session=True)
    try:
        for _ in range(100):
            if server.poll() is not None:
                raise RuntimeError('Apache startup failed')
            if (root / 'run/pid').exists():
                break
            time.sleep(.05)
        subprocess.run(['./gradlew', ':app:testStandardDebugUnitTest', '--tests', '*WebDavServerInteropTest', '--rerun'],
                       cwd=Path(__file__).resolve().parents[1], env={**os.environ, 'INKFLOW_TEST_DAV_DIR': str(root)}, check=True)
        import xml.etree.ElementTree as ET
        report = Path(__file__).resolve().parents[1] / 'app/build/test-results/testStandardDebugUnitTest'
        suite = ET.parse(next(report.glob('*WebDavServerInteropTest.xml'))).getroot()
        if any(suite.get(name) != value for name, value in [('tests', '1'), ('skipped', '0'), ('errors', '0'), ('failures', '0')]):
            raise RuntimeError('Expected one executed and passing server interop test')
    finally:
        server.terminate()
        server.wait(timeout=10)


if __name__ == '__main__':
    with tempfile.TemporaryDirectory(prefix='inkflow-webdav-') as directory:
        check(Path(directory))

# rpi5-1: the Raspberry Pi that runs eliaods

rpi5-1 (host name `eliaods`, user `akkapi`; SSH as `akkapi@rpi5-1`) is a Raspberry Pi 5
that runs the eliaods web application and, for its WS2812B LED strip, the LED server of
the rpi5LedStrip project. It must be reinstallable from a fresh Raspberry Pi OS (Trixie)
image with the files in this folder only: copy `user-data`, `meta-data` and
`network-config` to the root of the boot partition after flashing.

So every change on the Pi (packages, apt sources, services, configuration files, groups,
scripts in `/usr/local`) goes into `user-data` too, and gets an entry below: what was
changed and why, and where it lives in `user-data`, or why it is not automated. Check that
`user-data` still parses and that its scripts pass `bash -n`. Changing `instance-id` in
`meta-data` makes cloud-init run the first-boot configuration again on an installed Pi.

Not automated, never in git:

- akkapi's password hash (`passwd` in `user-data`, set before flashing);
- `~/.config/entsoe/env`: `ENTSOE_API_KEY`, `ELIAODS_LED_API_KEY`, `ELIAODS_LED_ENABLED`,
  `ELIAODS_LED_REQUESTS_ENABLED` and, with the LED server on this Pi,
  `ELIAODS_LED_SERVER_URL=http://localhost:8080`; `~/.bashrc` sources it;
- the LED server's API keys (`/etc/ledserver/api-keys`, with rpi5LedStrip's
  `scripts/ledserver-apikey.sh`) and LED names (`PUT /names`: `eliaodsStatus` for LED 0,
  `eliaodsRequests` for LED 1, saved in `/var/lib/ledserver/names.json`);
- ngrok's authtoken (`ngrok config add-authtoken <token>`).

The LED server's code is not in a public repository: it comes from the Mac, with
`scripts/deploy-ledserver.sh akkapi@rpi5-1` in rpi5LedStrip.

## 2026-12-31 – LED server prepared (not on the Pi yet)

For moving the LED strip from rpi5-2 to this Pi. `user-data` has it; on the Pi it is done
when the strip moves.

| Change on the Pi | Why | In `user-data` |
|---|---|---|
| Packages `cmake`, `pkg-config`; piolib cloned to `~/raspberrypi-utils` | Build `libws2812.so` on the Pi | `packages`; `runcmd` |
| `/etc/systemd/system/ledserver.service`, enabled | As on rpi5-2, with Debian's Java (`/usr/bin/java`) | `write_files`; `runcmd` |
| `/etc/ledserver.env` | Names file, API keys file, LED 0 expects heartbeats | `write_files` |
| `/opt/ledserver/releases` (akkapi), `/etc/ledserver` (`root:akkapi 0750`) | Releases and API keys | `runcmd` |
| `/etc/sudoers.d/ledserver` | The deploy restarts the service and shows its log over SSH, without a password | `write_files` |

## 2026-12-31 – the web application as a systemd service

| Change on the Pi | Why | In `user-data` |
|---|---|---|
| `/etc/systemd/system/eliaods-web.service`, enabled | Starts at boot and restarts after a crash, with the keys from `~/.config/entsoe/env` whatever shell started it; it ran in tmux before (`~/starteliaods`) | `write_files`; `runcmd`: `systemctl enable --now` |
| `/usr/local/sbin/build-eliaods.sh` | Clones eliaods (once), pulls and runs `sbt web/stage`; writes `web/conf/production.conf` with a new secret key when it is missing | `write_files`; `runcmd` runs it as akkapi |

## 16 December 2026 and later – done by hand, now in `user-data`

The Pi was installed with Raspberry Pi Imager (instance-id `rpi-imager-1797431248390`; its
files are still in `/boot/firmware`): host name, user `akkapi` with a password and the SSH
key, `avahi-daemon`, SSH. Afterwards, by hand:

| Change on the Pi | In `user-data` |
|---|---|
| Packages: `openjdk-25-jdk` (Java 25), `build-essential`, `git`, `curl`, `tmux`, `htop` | `packages` |
| sbt from its apt repository (`/etc/apt/sources.list.d/sbt.list`, `sbt_old.list`, key in `/etc/apt/trusted.gpg.d/scalasbt-release.gpg`) | `runcmd` |
| ngrok from its tarball in `/usr/local/bin`; its apt repository was added too (`ngrok.list`, `ngrok.asc`) but not used | `runcmd` installs the `ngrok` package from that repository instead |
| `~/eliaods`: a clone of eliaods, built with `sbt web/stage`; `web/conf/production.conf` (secret key, allowed hosts) | `build-eliaods.sh` |
| `~/.bashrc` sources `~/.config/entsoe/env` | Not automated: the file holds the keys and is created by hand |
| ngrok runs in a tmux session: `ngrok http 9000 --url https://midge-advanced-ladybird.ngrok-free.app` | Not automated (needs the authtoken) |

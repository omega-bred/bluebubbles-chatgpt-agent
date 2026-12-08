#!/usr/bin/env python3
import os
import threading
from pathlib import Path

import LXMF
import RNS


def env(name, default=""):
    return os.environ.get(name, default)


def log(message):
    print(message, flush=True)


class LxmfConfig:
    def __init__(self, base_dir):
        base = Path(base_dir)
        self.config_dir = Path(env("RNS_CONFIG_DIR", base / "reticulum"))
        self.storage_dir = Path(env("LXMF_STORAGE_DIR", base / "lxmf"))
        self.identity_path = Path(env("LXMF_IDENTITY_PATH", self.storage_dir / "identity"))
        self.remote = env("RNS_BACKBONE_REMOTE", "rnode-public.rnode.svc.cluster.local")
        self.port = int(env("RNS_BACKBONE_PORT", "4242"))
        self.stamp_cost = int(env("LXMF_STAMP_COST", "8"))
        self.outbound_method = env("LXMF_OUTBOUND_METHOD", "direct").lower()

    def prepare_storage(self):
        write_default_rns_config(self.config_dir, self.remote, self.port)
        self.storage_dir.mkdir(parents=True, exist_ok=True)

    def start_router(self, display_name):
        RNS.Reticulum(configdir=str(self.config_dir))
        router = LXMF.LXMRouter(storagepath=str(self.storage_dir))
        identity = load_or_create_identity(self.identity_path)
        destination = router.register_delivery_identity(
            identity, display_name=display_name, stamp_cost=self.stamp_cost
        )
        return router, destination


def start_announcements(router, destination, stop_event, interval, label="LXMF"):
    def announce_loop():
        while not stop_event.is_set():
            try:
                router.announce(destination.hash)
                log(f"Announced {label} destination {destination.hash.hex()}")
            except Exception as error:
                log(f"Failed {label} announce: {error}")
            stop_event.wait(interval)

    threading.Thread(target=announce_loop, daemon=True).start()


def write_default_rns_config(config_dir, remote, port):
    config_path = config_dir / "config"
    if config_path.exists():
        return
    config_dir.mkdir(parents=True, exist_ok=True)
    config_path.write_text(
        f"""[reticulum]
enable_transport = no
panic_on_interface_error = yes
respond_to_probes = yes

[interfaces]

[[Cluster RNode Backbone]]
  type = BackboneInterface
  enabled = yes
  mode = boundary
  remote = {remote}
  target_port = {port}
""",
        encoding="utf-8",
    )


def load_or_create_identity(identity_path):
    identity_path.parent.mkdir(parents=True, exist_ok=True)
    if identity_path.exists():
        return RNS.Identity.from_file(str(identity_path))
    identity = RNS.Identity()
    identity.to_file(str(identity_path))
    return identity


def hex_bytes(value):
    if value is None:
        return None
    if isinstance(value, bytes):
        return value.hex()
    return str(value)


def message_id(message):
    value = getattr(message, "message_id", None) or getattr(message, "hash", None)
    return hex_bytes(value)


def desired_lxmf_method(outbound_method):
    if outbound_method == "opportunistic":
        return LXMF.LXMessage.OPPORTUNISTIC
    if outbound_method == "propagated":
        return LXMF.LXMessage.PROPAGATED
    return LXMF.LXMessage.DIRECT


def build_lxmf_message(destination_identity, source_destination, content, title, outbound_method):
    destination = RNS.Destination(
        destination_identity, RNS.Destination.OUT, RNS.Destination.SINGLE, "lxmf", "delivery"
    )
    return LXMF.LXMessage(
        destination,
        source_destination,
        content,
        title or "",
        desired_method=desired_lxmf_method(outbound_method),
        include_ticket=True,
    )

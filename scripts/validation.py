from collections.abc import Mapping, Sequence
import json
import plistlib
import tomllib
from typing import TypeGuard


def is_record(value: object) -> TypeGuard[Mapping[object, object]]:
    return isinstance(value, dict)


def is_array(value: object) -> TypeGuard[Sequence[object]]:
    return isinstance(value, list)


def record(value: object) -> dict[str, object]:
    if not is_record(value):
        raise ValueError("expected dictionary")
    return {text(key): item for key, item in value.items()}


def array(value: object) -> Sequence[object]:
    if not is_array(value):
        raise ValueError("expected list")
    return value


def text(value: object) -> str:
    if not isinstance(value, str):
        raise ValueError("expected string")
    return value


def integer(value: object) -> int:
    if type(value) is not int:
        raise ValueError("expected integer")
    return value


def strings(value: object) -> dict[str, str]:
    return {key: text(item) for key, item in record(value).items()}


def read_json(data: bytes | str) -> object:
    value: object = json.loads(data)
    return value


def plist(data: bytes) -> dict[str, object]:
    value: object = plistlib.loads(data)
    return record(value)


def toml(data: str) -> dict[str, object]:
    value: object = tomllib.loads(data)
    return record(value)

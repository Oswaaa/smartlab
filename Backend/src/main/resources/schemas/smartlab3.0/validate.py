"""Read-only, offline validation of the SmartLab 3.0 schema package and examples."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
from urllib.parse import urljoin

from jsonschema import Draft7Validator, FormatChecker
from referencing import Registry, Resource


ROOT = Path(__file__).resolve().parent


def read_json(path: Path):
    return json.loads(path.read_text(encoding="utf-8"))


def walk(value):
    if isinstance(value, dict):
        yield value
        for child in value.values():
            yield from walk(child)
    elif isinstance(value, list):
        for child in value:
            yield from walk(child)


def require(condition: bool, message: str):
    if not condition:
        raise ValueError(message)


def load_schemas():
    schemas = {}
    registry = Registry()  # No network or filesystem retrieval callback.
    for path in sorted(ROOT.glob("*.schema.json")):
        schema = read_json(path)
        Draft7Validator.check_schema(schema)
        require(schema.get("$id") == path.name, f"Unexpected $id: {path.name}")
        # Give relative references an absolute local base in memory only.
        schema["$id"] = path.as_uri()
        schemas[path.name] = schema
        registry = registry.with_resource(path.as_uri(), Resource.from_contents(schema))
    return schemas, registry


def validate_package():
    schemas, registry = load_schemas()
    references = 0
    known_uris = {schema["$id"] for schema in schemas.values()}
    for schema in schemas.values():
        for node in walk(schema):
            if "$ref" not in node:
                continue
            uri = urljoin(schema["$id"], node["$ref"])
            require(uri.split("#", 1)[0] in known_uris, f"Non-local reference: {uri}")
            registry.resolver(schema["$id"]).lookup(node["$ref"])
            references += 1

    manifest = read_json(ROOT / "examples" / "manifest.json")
    examples = {}
    document_hashes = {}
    for name, schema_name in manifest.items():
        require(Path(name).name == name, f"Invalid example path: {name}")
        path = ROOT / "examples" / name
        value = read_json(path)
        Draft7Validator(
            schemas[schema_name], registry=registry, format_checker=FormatChecker()
        ).validate(value)
        examples[name] = value
        if "metadata" in value:
            meta = value["metadata"]
            key = (meta["documentId"], meta["revision"])
            require(key not in document_hashes, f"Duplicate example document: {key}")
            document_hashes[key] = hashlib.sha256(path.read_bytes()).hexdigest()

    for name, example in examples.items():
        for node in walk(example):
            if {"documentId", "revision", "contentHash"} <= node.keys():
                key = (node["documentId"], node["revision"])
                require(key in document_hashes, f"Missing example document: {name}: {key}")
                require(
                    document_hashes[key] == node["contentHash"],
                    f"Stale example reference: {name}: {key}",
                )

    capability = examples["adapter-capability.example.json"]
    for node in walk(capability):
        for key in ("inputSchema", "outputSchema", "valueSchema", "payloadSchema"):
            if key in node:
                Draft7Validator.check_schema(node[key])
    operations = {op["commandName"]: op for op in capability["operations"]}
    require(len(operations) == len(capability["operations"]), "Duplicate command names")
    plan = examples["experiment-plan.example.json"]
    for step in plan["steps"]:
        if step["kind"] != "INVOKE":
            continue
        invocation = step["invocation"]
        require(
            invocation["operation"]["adapter"] == invocation["device"]["adapter"]
            == capability["adapter"],
            "Example Adapter references do not agree",
        )
        operation = operations[invocation["operation"]["commandName"]]
        Draft7Validator(operation["inputSchema"], format_checker=FormatChecker()).validate(
            invocation["input"]
        )

    knowledge = examples["knowledge-document.example.json"]
    for chunk in knowledge["chunks"]:
        digest = hashlib.sha256(chunk["text"].encode("utf-8")).hexdigest()
        require(digest == chunk["contentHash"], "Example chunk hash mismatch")
        if "embedding" in chunk:
            require(digest == chunk["embedding"]["embeddedTextHash"], "Stale example embedding")

    print(
        f"PASS: {len(schemas)} Draft-07 schemas; {references} local references; "
        f"{len(examples)} examples; example document hashes, input and chunk checks."
    )
    return schemas, registry, examples


if __name__ == "__main__":
    validate_package()

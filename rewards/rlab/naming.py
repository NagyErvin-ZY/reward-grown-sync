"""Reward: naming (semantically meaningful names). Penalty points; lower is better.

- name_lies (2 points each): linguistic antipatterns that a signature shows (Arnaoudova et al. 2013):
    is/has/can/should/was/are/contains/exists method that does not return boolean,
    set* method that returns a value (fluent setters that `return this` are allowed),
    get* method that returns void,
    is/has/can/should variable or field whose type is not boolean.
- unclear_name (1 point each): a declared name with a part that is not a word, a known abbreviation,
    or a word of this codebase (Hofmeister et al. 2017: words are read 19% faster than letters and abbreviations).
- single_letter (1 point each): a one-letter name outside a loop counter, a catch parameter or a lambda parameter.

Names of @Override methods are not scored: the supertype decides them.
Codebase vocabulary: a part that is not a dictionary word but appears in names in >= VOCAB_MIN_FILES files
becomes a word of this codebase. `finalize` applies this rule after all files are read.
"""
import os
import re

from .core import TYPE_BODIES, TYPE_DECLS, has_annotation, text, walk

NAME, UNIT = "naming", "penalty points"
VOCAB_MIN_FILES = 5
_WORDS = None

ABBREVIATIONS = set("""
id ids url urls uri uris http https json xml yaml yml sql api apis io ui db dbs ms ns us utc uuid uuids jwt jwk jws
tls ssl tcp udp ip ipv dns cpu gpu gc jvm jdk jre jmx os ok src dst max min num nums len idx cnt msg msgs ctx
config configs args arg impl init auth util utils async sync enum enums param params spec specs req reqs resp
repo repos admin str int ints bool dir dirs tmp temp prev iter attr attrs buf bufs env envs exec info stats stat
meta cfg mgr cmd cmds pkg lib libs alloc addr addrs ack acks acl acls aes rsa sha md hmac otp sms gcm ecdsa
csv html css js ts jsx http2 grpc proto protobuf rpc rest crud dto dao dtos daos vo pojo bean beans orm jpa jdbc
jndi jaas ldap saml oidc oauth oauth2 sso mfa totp hotp webauthn fido kafka zk zookeeper raft jmh avro
ttl lru lfu fifo lifo eof crlf utf ascii hex base64 mime gzip zstd lz4 snappy crc crc32 checksum
stdin stdout stderr fd fds pid pids tid uid gid ui ux sdk aws gcp gcs s3 sqs sns dynamo dynamodb redis
lettuce netty jetty jersey dropwizard spring hibernate jackson guava slf4j logback log4j junit mockito
ns ms sec secs min mins hr hrs nanos millis micros ts epoch iso
ok nok npe ioe ex exc err errs fn fns func funcs lambda cb cbs op ops val vals var vars obj objs elem elems
len lens pos ptr ref refs rev seq seqs sig sigs txn txns tx rx xa wal sstable memtable lsm cql ddl dml
blob blobs uri cdn dns smtp imap tcp http1 ws wss qos sla slo nack nacks offs ser deser serde
servlet servlets codec codecs cert certs pem der guid guids lang regex regexp jar jars href mutex nonce salt
cipher ciphertext plaintext signup signin login logout email emails voip apns fcm webhook webhooks websocket
websockets localhost hostname keystore truststore datasource middleware namespace namespaces iterable nullable
serializable deserialize deserializer serializer serialized deserialized enqueue dequeue upsert upserts
tombstone tombstones unmarshal marshal marshaller unmarshaller tokenizer lexer parser parsers stacktrace
boolean booleans char chars byte bytes bool bools int long float double void null nulls
""".split())

_SPLIT = re.compile(r"[A-Z]+(?=[A-Z][a-z])|[A-Z]?[a-z]+|[A-Z]+|\d+")
_SUFFIXES = (("ies", "y"), ("ied", "y"), ("ier", "y"), ("iers", "y"), ("ings", ""), ("ing", ""), ("ing", "e"),
             ("ed", ""), ("ed", "e"), ("es", ""), ("s", ""), ("ers", ""), ("ers", "e"), ("er", ""), ("er", "e"),
             ("ors", ""), ("ors", "e"), ("or", ""), ("or", "e"), ("est", ""), ("est", "e"), ("iest", "y"), ("ly", ""), ("able", ""), ("able", "e"), ("ible", ""),
             ("ment", ""), ("ments", ""), ("ness", ""), ("ation", "ate"), ("ation", "e"), ("ations", "ate"),
             ("ation", ""), ("ity", ""), ("ize", ""), ("izes", ""), ("ized", ""), ("izer", ""), ("al", ""),
             ("ive", ""), ("ive", "e"), ("ion", ""), ("ion", "e"), ("ions", ""), ("ions", "e"))
_PREFIXES = ("un", "re", "pre", "sub", "de", "dis", "non", "multi", "over", "under", "auto", "co", "inter",
             "super", "micro", "mini", "mis", "post", "trans", "bi", "tri", "semi", "anti", "out", "up", "in")
_PARTICLES = {"up", "in", "on", "by", "to", "of", "at", "out", "off", "id", "io"}
_BOOL_PREFIX = re.compile(r"^(is|has|can|should|was|are|contains|exists)(?=[A-Z0-9_]|$)")
_ASYNC_VOID = re.compile(r"^(CompletableFuture|CompletionStage|Future|Mono|Uni|ListenableFuture)<(Void|\?)>$")
_VAR_BOOL_PREFIX = re.compile(r"^(is|has|can|should)(?=[A-Z])")
_BOOL_TYPES = re.compile(r"^(boolean|Boolean|AtomicBoolean|BooleanSupplier|Predicate(<.*>)?|Supplier<Boolean>|var|"
                         r"(CompletableFuture|CompletionStage|Future|Mono|Single|Uni|Optional)<Boolean>|"
                         r"Function<.*,\s*Boolean>|BiPredicate<.*>)$")


def words():
    global _WORDS
    if _WORDS is None:
        path = os.path.join(os.path.dirname(__file__), "data", "words.txt")
        with open(path, encoding="utf-8") as f:
            _WORDS = {w.strip() for w in f if len(w.strip()) >= 2}
    return _WORDS


def split_identifier(name):
    return [t.lower() for t in _SPLIT.findall(name) if not t.isdigit()]


def _base_word(tok):
    w = words()
    if tok in w or tok in ABBREVIATIONS:
        return True
    for suf, rep in _SUFFIXES:
        if tok.endswith(suf) and len(tok) - len(suf) >= 3:
            base = tok[: -len(suf)] + rep
            if base in w or base in ABBREVIATIONS:
                return True
            if suf in ("ing", "ed", "er", "ers", "ings") and len(base) >= 4 and base[-1] == base[-2] and base[:-1] in w:
                return True
    return False


def is_word(tok, vocab=frozenset()):
    if len(tok) <= 1 or tok in vocab or _base_word(tok):
        return True
    for p in _PREFIXES:
        if tok.startswith(p) and len(tok) - len(p) >= 3 and _base_word(tok[len(p):]):
            return True
    for i in range(2, len(tok) - 1):  # compound written as one word: timestamp, username, lookup, online
        a, b = tok[:i], tok[i:]
        if (len(a) >= 3 or a in _PARTICLES) and _base_word(a) and (b in _PARTICLES or (len(b) >= 3 and _base_word(b))):
            return True
    return False


def _declared(ctx):
    """Yield (name_node, kind, allow_single_letter, type_text)."""
    for n in walk(ctx.root):
        t = n.type
        if t in TYPE_DECLS:
            yield n.child_by_field_name("name"), "type", False, None
        elif t == "method_declaration":
            if not has_annotation(n, "Override"):
                yield n.child_by_field_name("name"), "method", False, text(n.child_by_field_name("type"))
        elif t in ("field_declaration", "constant_declaration", "local_variable_declaration"):
            kind = "field" if t != "local_variable_declaration" else "local"
            in_for = n.parent is not None and n.parent.type == "for_statement"
            ty = text(n.child_by_field_name("type"))
            for d in n.children:
                if d.type == "variable_declarator":
                    yield d.child_by_field_name("name"), kind, in_for, ty
        elif t == "formal_parameter":
            yield n.child_by_field_name("name"), "param", False, text(n.child_by_field_name("type"))
        elif t == "spread_parameter":
            for d in n.children:
                if d.type == "variable_declarator":
                    yield d.child_by_field_name("name"), "param", False, None
        elif t == "catch_formal_parameter":
            yield n.child_by_field_name("name"), "catch", True, None
        elif t == "enhanced_for_statement":
            yield n.child_by_field_name("name"), "loop_var", False, text(n.child_by_field_name("type"))
        elif t == "resource":
            nm = n.child_by_field_name("name")
            if nm is not None:
                yield nm, "resource", False, text(n.child_by_field_name("type"))
        elif t == "lambda_expression":
            p = n.child_by_field_name("parameters")
            if p is not None:
                if p.type == "identifier":
                    yield p, "lambda", True, None
                else:
                    for x in p.children:
                        if x.type == "identifier":
                            yield x, "lambda", True, None
                        elif x.type == "formal_parameter":
                            yield x.child_by_field_name("name"), "lambda", True, None


def _name_lies(ctx):
    out = []
    for m in ctx.methods:
        if m.is_ctor or has_annotation(m.node, "Override"):
            continue
        rtype = text(m.node.child_by_field_name("type"))
        name = m.name
        if _BOOL_PREFIX.match(name) and not _BOOL_TYPES.match(rtype):
            out.append((m.line, name, f"{name}() returns {rtype}, not boolean"))
        elif re.match(r"^set[A-Z]", name) and rtype != "void" and not _ASYNC_VOID.match(rtype):
            owner = m.owner.name.split(".")[-1] if m.owner is not None else ""
            body = m.body
            fluent = rtype == owner or re.fullmatch(r"[A-Z]", rtype) is not None or (
                body is not None and any(x.type == "return_statement" and any(c.type == "this" for c in x.children)
                                         for x in walk(body, skip=TYPE_BODIES)))
            if not fluent:
                out.append((m.line, name, f"{name}() is a setter but returns {rtype}"))
        elif re.match(r"^get[A-Z]", name) and rtype == "void":
            out.append((m.line, name, f"{name}() is a getter but returns void"))
    return out


def analyze(ctx):
    lies, single, unclear = [], [], []
    for line, name, why in _name_lies(ctx):
        lies.append({"line": line, "name": name, "points": 2, "why": why})
    for node, kind, allow_single, ty in _declared(ctx):
        if node is None:
            continue
        name = text(node)
        if name == "_" or not name:
            continue
        ln = node.start_point[0] + 1
        if kind in ("field", "local", "param", "loop_var", "resource") and _VAR_BOOL_PREFIX.match(name) and ty \
                and not _BOOL_TYPES.match(ty):
            lies.append({"line": ln, "name": name, "points": 2, "why": f"{name} sounds boolean but is {ty}"})
        if len(name) == 1:
            if not allow_single:
                single.append({"line": ln, "name": name, "points": 1, "why": f"one-letter {kind} name"})
            continue
        bad = sorted({t for t in split_identifier(name) if not is_word(t)})
        if bad:
            unclear.append({"line": ln, "name": name, "points": 1, "why": f"{kind}: unclear part(s) {', '.join(bad)}",
                            "unknown": bad})
    value = sum(x["points"] for x in lies + single + unclear)
    items = sorted(lies, key=lambda x: x["line"])[:6] + single[:2] + unclear[:4]
    return {"value": value, "items": items,
            "extra": {"breakdown": {"name_lies": 2 * len(lies), "single_letter": len(single), "unclear_name": len(unclear)},
                      "unclear": unclear}}


def build_vocab(file_results, min_files=VOCAB_MIN_FILES):
    """Parts that are not words but appear in names in >= min_files files: the vocabulary of this codebase."""
    from collections import Counter
    df = Counter()
    for r in file_results:
        toks = set()
        for u in r["naming"]["extra"]["unclear"]:
            toks.update(u["unknown"])
        df.update(toks)
    return frozenset(t for t, c in df.items() if c >= min_files)


def finalize(file_result, vocab):
    """Remove the 'unclear' points for parts that are in the codebase vocabulary."""
    nm = file_result["naming"]
    still = [u for u in nm["extra"]["unclear"] if any(t not in vocab for t in u["unknown"])]
    removed = len(nm["extra"]["unclear"]) - len(still)
    nm["value"] -= removed
    nm["extra"]["breakdown"]["unclear_name"] = len(still)
    nm["extra"]["unclear"] = still
    nm["items"] = [i for i in nm["items"] if "unknown" not in i or any(t not in vocab for t in i["unknown"])]
    return file_result

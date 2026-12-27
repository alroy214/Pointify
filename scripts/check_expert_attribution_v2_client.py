"""Networkless cross-check of the actual reviewed client against this producer.

Run only from a signer-free fixture with separately pinned client checkout.
No copied client code, live endpoints, credentials, repository writes or mocks
of the parser/commitment. The test uses genuine synthetic stored asset bytes.
"""
from argparse import ArgumentParser
from pathlib import Path
import os
import subprocess
import sys

from test_stage_expert_attribution_v2 import fixture, RawFixture, stage

CLIENT = "98930db5dfa73628ba6f0b48a4caf30551383a53"
CLIENT_ASSERTIONS = r'''
from io import BytesIO
import json
import sys
from verify_public_cursor_library_workflow import _bundle, _MAGIC
from expert_library_attribution_contract import expert_proof_commitment
from library_release_assets import Unavailable
from firebase_gallery_catalog import Unavailable as CatalogUnavailable

raw=sys.stdin.buffer.read()
stream=BytesIO(raw)
manifest_bytes, result=_bundle(stream.read,len(raw),capture=True,expert_attribution=True)
regular, expert, assets, proof, commitment=result
assert stream.tell()==len(raw)
assert len(regular["rows"])==2 and len(expert["rows"])==2 and len(assets)==8
assert len(proof)==2 and {row["name"] for row in proof}=={"@lunar_otter_1234"}
assert expert_proof_commitment(expert,proof)==commitment==json.loads(manifest_bytes)["expertProofCommitment"]

def denied(payload, **kwargs):
    try:
        _bundle(BytesIO(payload).read,len(payload),**kwargs)
    except (Unavailable,CatalogUnavailable):
        return
    raise AssertionError("untrusted v2 fixture was accepted")

denied(raw,capture=True,expert_attribution=False)
# Change an owner alias without changing the asset bytes or section length.
start=len(_MAGIC)
mlen=int.from_bytes(raw[start:start+4],"big")
start+=4+mlen
clen=int.from_bytes(raw[start:start+4],"big")
start+=4
catalog=json.loads(raw[start:start+clen])
catalog["expertProof"][0]["alias"]="c"*32
changed=json.dumps(catalog,ensure_ascii=True,sort_keys=True,separators=(",", ":")).encode("ascii")
assert len(changed)==clen
denied(raw[:start]+changed+raw[start+clen:], capture=True, expert_attribution=True)
print("actual reviewed client accepted atomic producer bundle; rejected v1 downgrade and altered alias")
'''


def main():
    parser=ArgumentParser()
    parser.add_argument("--client-checkout", type=Path, required=True)
    args=parser.parse_args()
    client=args.client_checkout.resolve(strict=True)
    # The CI job checks out this immutable source, then invokes this script in
    # the same unshared network namespace and env-i as the producer tests.
    observed=subprocess.run(["git","rev-parse","HEAD"],cwd=client,check=True,capture_output=True,text=True).stdout.strip()
    if observed!=CLIENT:
        raise RuntimeError("reviewed client revision mismatch")
    source, _, _=fixture()
    staged=stage(RawFixture(source),source)
    size, parts=staged.bundle()
    bundle=b"".join(parts)
    if size!=len(bundle):
        raise RuntimeError("producer bundle size mismatch")
    root=client/"prototypes/expert-community-publisher"
    paths=(client/"scripts",root,root/"recipe-v2",root/"hosting",root/"hosting/render",
           root/"hosting/vercel",client/"prototypes/regular-gallery-final-artifact")
    env={"HOME":os.environ["HOME"],"PATH":os.environ["PATH"],"PYTHONNOUSERSITE":"1",
         "PYTHONPATH":os.pathsep.join(str(path) for path in paths)}
    subprocess.run([sys.executable,"-c",CLIENT_ASSERTIONS],cwd=client,env=env,input=bundle,check=True)


if __name__=="__main__":
    main()

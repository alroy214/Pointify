"""Exactly one same-run protected owner allocation read before native account login."""
import json
import os
import re
import sys
from urllib.request import Request, ProxyHandler, HTTPRedirectHandler, build_opener
from urllib.parse import parse_qsl, quote, urlsplit, urlunsplit

BRANCH='refs/heads/review/native-owner-allocation-preflight'
WORKFLOW='alroy214/Pointify/.github/workflows/review-native-owner-allocation-preflight.yml@'+BRANCH
AUDIENCE='urn:pointify:render:preview:native-owner-allocation-preflight:v1'
URL='https://pointify-expert-preview-backup.onrender.com/api/expert/v2/gallery/native-owner-allocation-preflight'
REQUEST=b'{"schema":1,"purpose":"native-owner-allocation-preflight"}'
CANDIDATE='f9c8c069ddc1a7679b8c39415b7f287729f7027213354358ea05857bce2d8e03'
HEX=re.compile('[a-f0-9]{64}')

class Stop(Exception): pass
class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs): return None

# Standalone copy of the narrowly scoped token mint from frozen main
# 88999728a8735992caa3015ee1d1711ec394d8ba. No gallery helper imports,
# no extra credentials, no network until the existing exact workflow gate passes.
_ACTIONS_HOST = re.compile(r"(?:[a-z0-9-]+\.)+actions\.githubusercontent\.com")
_TOKEN = re.compile(r"[A-Za-z0-9._~+/-]{1,8192}={0,2}")
def _mint_job_token(env, audience):
    # Callers must perform their own exact workflow and audience checks before minting.
    endpoint = env.get("ACTIONS_ID_TOKEN_REQUEST_URL")
    if not endpoint:
        raise Stop("oidc-endpoint-missing")
    phase = "oidc-endpoint-rejected"
    try:
        # Reject raw characters urlsplit might otherwise silently strip.
        if any(ord(char) <= 32 or ord(char) == 127 or char == "\\" for char in endpoint):
            raise Stop()
        base = urlsplit(endpoint)
        if (len(endpoint) > 4096 or base.scheme != "https" or not _ACTIONS_HOST.fullmatch(base.hostname or "")
                or base.username is not None or base.password is not None or base.port is not None
                or "#" in endpoint):
            raise Stop()
        phase = "oidc-path-rejected"
        # GitHub supplies an opaque route. Reject a network-path reference at the start
        # but do not normalize or interpret any segment of an origin-form path.
        path = base.path or "/"
        if not path.startswith("/") or path.startswith("//"):
            raise Stop()
        phase = "oidc-query-rejected"
        if any(key == "audience" for key, _ in parse_qsl(base.query, max_num_fields=16)):
            raise Stop()
        credential = env.get("ACTIONS_ID_TOKEN_REQUEST_TOKEN")
        if not credential:
            raise Stop("oidc-credential-missing")
        phase = "oidc-credential-rejected"
        if not _TOKEN.fullmatch(credential):
            raise Stop()
        query = (base.query + "&" if base.query else "") + "audience=" + quote(audience, safe="")
        url = urlunsplit((base.scheme, base.netloc, path, query, ""))
        req = Request(url, method="GET", headers={"Authorization": "Bearer " + credential,
                                                  "Accept": "application/json", "Cache-Control": "no-store"})
        if req.type != "https" or req.host != base.netloc or req.selector != f"{path}?{query}":
            raise Stop("oidc-path-rejected")
        phase = "oidc-transport"
        with build_opener(ProxyHandler({}), NoRedirect()).open(req, timeout=4) as reply:
            phase = "oidc-response"
            if reply.status != 200 or reply.geturl() != url or reply.headers.get_content_type() != "application/json":
                raise Stop()
            raw = reply.read(16_385)
        if not 1 <= len(raw) <= 16_384:
            raise Stop()
        token = json.loads(raw)["value"]
        if type(token) is not str or not 1 <= len(token) <= 8192:
            raise Stop()
        return token
    except Stop:
        raise
    except Exception:
        raise Stop(phase) from None

def need(ok):
    if not ok: raise Stop()

def unique(rows):
    result={}
    for key,value in rows:
        need(key not in result); result[key]=value
    return result

def main():
    env=os.environ; sha=env.get('GITHUB_SHA','')
    expected={'GITHUB_ACTIONS':'true','RUNNER_ENVIRONMENT':'github-hosted','GITHUB_REPOSITORY':'alroy214/Pointify',
              'GITHUB_REPOSITORY_ID':'1485379041','GITHUB_ACTOR_ID':'31711733','GITHUB_RUN_ATTEMPT':'1','GITHUB_EVENT_NAME':'push',
              'GITHUB_REF':BRANCH,'GITHUB_WORKFLOW_REF':WORKFLOW,'GITHUB_WORKFLOW_SHA':sha,'QA_OWNER_REVIEW_SHA':sha}
    need(re.fullmatch('[a-f0-9]{40}',sha) and all(env.get(k)==v for k,v in expected.items()))
    run_id=env.get('GITHUB_RUN_ID',''); need(re.fullmatch('[1-9][0-9]{0,18}',run_id))
    token=_mint_job_token(env,AUDIENCE)
    need(type(token) is str and 1<=len(token)<=8192 and re.fullmatch(r'[A-Za-z0-9._~-]+',token))
    request=Request(URL,method='POST',data=REQUEST,headers={'Authorization':'Bearer '+token,'Content-Type':'application/json','Accept':'application/json','Cache-Control':'no-cache'})
    del token
    with build_opener(ProxyHandler({}),NoRedirect()).open(request,timeout=50) as reply:
        need(reply.status==200 and reply.geturl()==URL and reply.headers.get_content_type()=='application/json' and not reply.headers.get_all('Content-Encoding'))
        raw=reply.read(8193); need(0<len(raw)<=8192)
    report=json.loads(raw.decode('ascii'),object_pairs_hook=unique)
    keys={'schema','ready','bankExists','slotsChecked','occupiedCount','freeCount','hiddenCount','legacyCount','pendingHeadCount','existingHeadReceiptCount','recipeAbsent','candidateSha256','slotSnapshotSha256','newOperationCheckDeferred'}
    need(type(report) is dict and set(report)==keys and type(report['schema']) is int and report['schema']==1)
    need(all(report[k] is True for k in ('ready','bankExists','recipeAbsent','newOperationCheckDeferred')))
    counts=('slotsChecked','occupiedCount','freeCount','hiddenCount','legacyCount','pendingHeadCount','existingHeadReceiptCount')
    need(all(type(report[k]) is int and 0<=report[k]<=10 for k in counts) and report['slotsChecked']==10
         and report['freeCount']>0 and report['occupiedCount']+report['freeCount']==10
         and report['hiddenCount']<=report['occupiedCount'] and report['pendingHeadCount']<=report['existingHeadReceiptCount']
         and report['legacyCount']+report['existingHeadReceiptCount']==report['occupiedCount'])
    need(report['candidateSha256']==CANDIDATE and type(report['slotSnapshotSha256']) is str and HEX.fullmatch(report['slotSnapshotSha256']))
    with open(env['GITHUB_OUTPUT'],'a',encoding='ascii') as output:
        output.write('ready=true\nowner_witness_sha256='+report['slotSnapshotSha256']+'\ncandidate_sha256='+CANDIDATE+'\nowner_read_run_id='+run_id+'\n')
    print('owner-allocation-read=complete; existing-bank=true; slots=10; free='+str(report['freeCount'])+'; hidden='+str(report['hiddenCount'])+'; planned-recipe-absent=true; new-operation-check-deferred=true',flush=True)

if __name__=='__main__':
    try: main()
    except Exception:
        print('owner-allocation-stop=unavailable-or-blocked; no native account action; no retry',file=sys.stderr)
        sys.exit(1)

"""Exactly one same-run protected owner allocation read before native account login."""
import json
import os
import re
import sys
from urllib.request import Request, ProxyHandler, HTTPRedirectHandler, build_opener
from prepare_regular_gallery_workflow import _mint_job_token

BRANCH='refs/heads/review/native-owner-allocation-preflight'
WORKFLOW='alroy214/Pointify/.github/workflows/review-native-owner-allocation-preflight.yml@'+BRANCH
AUDIENCE='urn:pointify:render:preview:native-owner-allocation-preflight:v1'
URL='https://pointify-expert-preview-backup.onrender.com/api/expert/v2/gallery/native-owner-allocation-preflight'
REQUEST=b'{"schema":1,"purpose":"native-owner-allocation-preflight"}'
CANDIDATE='917cd4f1fcfd74f4bc214d7a025b6b571626e7b5671aec6dfa60341265c8fac8'
HEX=re.compile('[a-f0-9]{64}')

class Stop(Exception): pass
class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs): return None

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

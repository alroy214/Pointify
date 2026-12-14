
import runpy
from pathlib import Path

ns = runpy.run_path(str(Path(__file__).with_name('review_disposable_vector_census.py')))
uid='fixture_U'
read='2026-12-14T18:00:00Z'
prefix=ns['PREFIX']
root=prefix+'/designs/'+uid+'_1'
def transport(kind):
 def request(method,url,*,params=None,payload=None):
  if url==ns['IDENTITY']: return {'users':[{'localId':uid,'createdAt':'123'}]}
  if url.endswith(':batchGet'):
   return [{'readTime':read,'found':{'name':n}} if n==root else {'readTime':read,'missing':n} for n in payload['documents']]
  if url.endswith(':runQuery'): 
   name=root if kind!='legacy' else prefix+'/designs/old_named_root'
   return [{'readTime':read,'document':{'name':name,'updateTime':read,'fields':{'slot':{'stringValue':'1'}}}}]
  if url.endswith(':listCollectionIds'):
   if '/payload/icon:' in url: return {'collectionIds':['nested'] if kind=='nested' else []}
   return {'collectionIds':['payload'] if uid+'_1:' in url else []}
  assert url.endswith('/payload')
  return {'documents':[{'name':root+'/payload/'+('peer' if kind=='peer' else 'icon'),'updateTime':read}]}
 return request
result=ns['inspect_vector'](transport('ok'),uid,123)
assert len(result['slots'])==10 and result['slots'][0]['paths']==['payload/icon']
for case in ['legacy','nested','peer']:
 try: ns['inspect_vector'](transport(case),uid,123)
 except ValueError: pass
 else: raise AssertionError(case)
print('4 dry-run cases passed')

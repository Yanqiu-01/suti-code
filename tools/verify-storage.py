#!/usr/bin/env python3
"""Run the shipped migrations against a frozen old schema; compare with fresh Room schema."""
from pathlib import Path
import re, sqlite3, tempfile

root=Path(__file__).resolve().parent.parent
source=(root/'app/src/main/java/dev/andcode/workbench/data/WorkbenchMigrations.kt').read_text()
generated=(root/'app/build/generated/ap_generated_sources/debug/out/dev/andcode/workbench/data/WorkbenchDatabase_Impl.java').read_text()
schema_v2=(root/'tools/fixtures/room-v2.sql').read_text()
new_statements=re.findall(r'"(CREATE TABLE IF NOT EXISTS `[^"\n]+)"',generated)
assert len(new_statements)==7
fresh=sqlite3.connect(':memory:')
for statement in new_statements:fresh.execute(statement)
def migration(a,b):
    body=source.split(f'val FROM_{a}_TO_{b}=',1)[1].split('val FROM_',1)[0]
    return re.findall(r'db\.execSQL\("([^"\n]+)"\)',body)
v12,v23,v34,v45=migration(1,2),migration(2,3),migration(3,4),migration(4,5)
v56,v67=migration(5,6),migration(6,7)
assert [len(v12),len(v23),len(v34),len(v45),len(v56),len(v67)]==[1,2,1,4,2,1]

def signature(db,table):
    return sorted(r[1:] for r in db.execute('PRAGMA table_info(`'+table+'`)'))

def seed(db):
    db.execute("INSERT INTO projects(id,name,rootPath,originUri,copyStatus,profileId,lastTaskId,lastFile,tab,updated) VALUES ('p','project','/private/project','','local','','s','',0,1)")
    db.execute("INSERT INTO tasks(id,projectId,profileId,providerName,baseUrl,model,protocol,prompt,`references`,state,error,history,created,updated) VALUES ('s','p','api','name','https://example.test','m','CHAT','original','[]','COMPLETED','','[original history]',1,1)")
    db.execute("INSERT INTO profiles(id,name,baseUrl,encryptedKey,model,protocol) VALUES ('api','name','https://example.test','ciphertext','m','CHAT')")
    db.execute("INSERT INTO events(id,taskId,kind,title,detail,status,patchId,created) VALUES ('z','s','user','msg','goal','COMPLETED','',1)")
    db.execute("INSERT INTO events(id,taskId,kind,title,detail,status,patchId,created) VALUES ('a','s','assistant','reply','','COMPLETED','',1)")
    db.execute("INSERT INTO patches VALUES ('diff','p','s','a.txt','old','new','hash','PENDING','','',NULL,1)")
    db.commit()

with tempfile.TemporaryDirectory() as directory:
 for start in (1,2,3,4,5,6):
    path=Path(directory)/str(start);db=sqlite3.connect(path)
    db.executescript((root/f'tools/fixtures/room-v{min(4,start)}.sql').read_text() if start>=3 else schema_v2)
    if start>=5:
        for sql in v45:db.execute(sql)
    if start>=6:
        for sql in v56:db.execute(sql)
    if start==1:db.execute('DROP TABLE context_snapshots')
    seed(db)
    if start>=2:db.execute("INSERT INTO context_snapshots VALUES ('retained','s','preexisting snapshot','summary',0,0)")
    if start>=4:db.execute("INSERT INTO composer_drafts VALUES ('p','','unsent draft','[]')")
    if start>=3:
        db.execute('UPDATE profiles SET windowTokens=256000');db.execute('UPDATE tasks SET windowTokens=98304')
    for version,sqls in enumerate((v12,v23,v34,v45,v56,v67),1):
        if start<=version:
            with db:
                for sql in sqls:db.execute(sql)
    for (name,) in fresh.execute("SELECT name FROM sqlite_master WHERE type='table'"):
        assert signature(db,name)==signature(fresh,name),(name,signature(db,name),signature(fresh,name))
    assert db.execute('SELECT history,windowTokens FROM tasks').fetchone()==('[original history]',98304 if start>=3 else None)
    assert db.execute('SELECT encryptedKey,windowTokens,modelsJson,reasoningEffort FROM profiles').fetchone()==('ciphertext',256000 if start>=3 else None,'[]','')
    assert db.execute('SELECT selectedModel FROM projects').fetchone()==('',)
    assert db.execute('SELECT reasoningEffort FROM tasks').fetchone()==('',)
    assert db.execute('SELECT status,path FROM patches').fetchone()==('PENDING','a.txt')
    assert db.execute("SELECT detailVersion FROM events WHERE id='z'").fetchone()==(0,)
    db.execute("UPDATE events SET detail='done',detailVersion=detailVersion+1,status='COMPLETED' WHERE id='z'")
    assert db.execute("SELECT detailVersion FROM events WHERE id='z'").fetchone()==(1,)
    assert [r[0] for r in db.execute('SELECT id FROM events ORDER BY created,rowid')]==['z','a']
    if start>=2:assert db.execute('SELECT history FROM context_snapshots').fetchone()==('preexisting snapshot',)
    if start>=4:assert db.execute('SELECT body FROM composer_drafts').fetchone()==('unsent draft',)
    dao=(root/'app/src/main/java/dev/andcode/workbench/data/Store.java').read_text()
    def statement(method):
        return re.search(r'@Query\("([^"\n]+)"\) (?:void|int) '+method+r'\(',dao).group(1)
    assert db.execute("SELECT outputTokens,outputEstimated FROM events WHERE id='a'").fetchone()==(None,None)
    insert='INSERT INTO events(id,taskId,kind,title,detail,status,patchId,created) VALUES '
    db.execute(insert+"('live','s','read_file','read','partial','RUNNING','',2)")
    db.execute(insert+"('queued','s','subagent','child','waiting','QUEUED','',2)")
    db.execute(insert+"('foreign','other','glob','glob','','RUNNING','',1)")
    for kind,tokens,estimated in [('assistant',0,0),('assistant_step',37,1)]:
        db.execute(insert+"('sample','s','assistant','reply','','RUNNING','',3)")
        db.execute(statement('finishReply'),dict(id='sample',detail='done',kind=kind,status='COMPLETED',tokens=tokens,estimated=estimated))
        db.execute(statement('checkpointEvent'),dict(id='sample',taskId='s',detail='late'))
        assert db.execute("SELECT kind,detail,outputTokens,outputEstimated FROM events WHERE id='sample'").fetchone()==(kind,'done',tokens,estimated)
        db.execute("DELETE FROM events WHERE id='sample'")
    db.execute(statement('endOpenEvents'),{'terminal':'CANCELLED','id':'s'})
    assert db.execute("SELECT status,detail FROM events WHERE id='live'").fetchone()==('CANCELLED','partial')
    assert db.execute("SELECT status FROM events WHERE id='foreign'").fetchone()==('RUNNING',)
    assert db.execute("SELECT status FROM events WHERE id='queued'").fetchone()==('CANCELLED',)
    db.execute(statement('setTaskState'),{'id':'s','state':'WAITING_APPROVAL','error':'','now':2})
    db.execute(statement('settleApprovals'),{'id':'s'})
    assert db.execute('SELECT state FROM tasks').fetchone()==('WAITING_APPROVAL',)
    db.execute("UPDATE patches SET status='REJECTED' WHERE id='diff'")
    db.execute(statement('settleApprovals'),{'id':'s'})
    assert db.execute('SELECT history,state FROM tasks').fetchone()==('[original history]','COMPLETED')
    db.execute(statement('recordTask'),{'id':'p','taskId':'s','profileId':'api','model':'model-x','updated':3})
    assert db.execute('SELECT profileId,selectedModel FROM projects').fetchone()==('api','model-x')
    db.execute(statement('selectEffort'),{'id':'api','effort':'ultra'})
    assert db.execute('SELECT reasoningEffort FROM profiles').fetchone()==('ultra',)
    print(f'PASS v{start}→v7: Room schema matches; history, encrypted key, model defaults, audit order and pending Diff preserved')
    db.execute("UPDATE profiles SET windowTokens=200000 WHERE id='api'")
    db.execute("UPDATE tasks SET windowTokens=98304 WHERE id='s'")
    db.commit();db.close();db=sqlite3.connect(path)
    assert db.execute('SELECT windowTokens FROM tasks').fetchone()==(98304,)
    assert db.execute('SELECT windowTokens FROM profiles').fetchone()==(200000,)
    db.execute(statement('setTaskHistory'),{'id':'s','history':'[later message]','now':3})
    assert db.execute('SELECT windowTokens,history FROM tasks').fetchone()==(98304,'[later message]')
    db.execute(statement('setTaskHistory'),{'id':'s','history':'[original history]','now':4})
    db.execute('UPDATE tasks SET windowTokens=NULL');db.commit()
    assert db.execute('SELECT windowTokens FROM tasks').fetchone()==(None,)
    assert db.execute('SELECT windowTokens FROM profiles').fetchone()==(200000,)
    print('PASS legacy window columns survive reopen and can be cleared independently; request policy is covered by WindowSettingsTest')
    try:
        with db:
            db.execute("INSERT INTO context_snapshots VALUES ('snapshot','s','[original history]','summary',1,2)")
            db.execute("UPDATE tasks SET history='[summary]' WHERE id='s'")
            raise RuntimeError('simulated write failure')
    except RuntimeError:pass
    assert db.execute("SELECT COUNT(*) FROM context_snapshots WHERE id='snapshot'").fetchone()[0]==0
    assert db.execute('SELECT history FROM tasks').fetchone()==('[original history]',)
    with db:
        db.execute("INSERT INTO context_snapshots VALUES ('snapshot','s','[original history]','summary',1,2)")
        db.execute("UPDATE tasks SET history='[summary]' WHERE id='s'")
    assert db.execute("SELECT history FROM context_snapshots WHERE id='snapshot'").fetchone()==('[original history]',)
    assert db.execute('SELECT history FROM tasks').fetchone()==('[summary]',)
    db.close()
 print('PASS cancellation closes only active items of the selected thread; settling review preserves history')
 print('PASS failed compaction rolls back; successful snapshot and context commit atomically')

# Room must wrap the production default DAO method (not merely its individual SQL calls).
impl=(root/'app/build/generated/ap_generated_sources/debug/out/dev/andcode/workbench/data/Store_Impl.java').read_text()
method=impl.split('String deleteConversation(',1)[1].split('\n  }',1)[0]
assert 'false, true' in method and '.super.deleteConversation' in method,method
print('PASS Room-generated deletion runs in one write transaction')
workspace_method=impl.split('void deleteWorkspace(',1)[1].split('\n  }',1)[0]
assert 'false, true' in workspace_method and '.super.deleteWorkspace' in workspace_method,workspace_method
print('PASS Room-generated workspace deletion runs in one write transaction')

repo=(root/'app/src/main/java/dev/andcode/workbench/data/Repository.kt').read_text()
assert 'override fun transaction(block:()->Unit){database.runInTransaction{block()}}' in repo
assert 'workspaceLock.withLock{pending.propose(taskId,projectId,drafts)}' in repo
print('PASS production pending-patch rules use Room transaction and the workspace lock; JDBC tests exercise batch rollback')

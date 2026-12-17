"""EventHub demo workflow and public seat updates. All writes are conditional."""
import json, os, time, uuid, ssl, socket
from datetime import datetime, timezone
from decimal import Decimal
import boto3
from botocore.exceptions import ClientError

PREFIX = 'eventhub-dev-'
def s(x): return {'S': str(x)}
def n(x): return {'N': str(x)}
def string(a,k): return a.get(k,{}).get('S','')
def number(a,k): return int(a.get(k,{}).get('N','0'))
def db(): return boto3.client('dynamodb')
def get(d,t,key): return d.get_item(TableName=PREFIX+t,Key=key,ConsistentRead=True).get('Item',{})
def err(code,message): return {'code':code,'body':{'message':message}}
def response(code,body): return {'statusCode':code,'headers':{'content-type':'application/json','cache-control':'no-store'},'body':json.dumps(body,separators=(',',':'))}
def outcome_status(outcome): return 'PAID' if outcome=='success' else 'PAYMENT_FAILED'
def replay(a,owner,order,outcome):
    return string(a,'ownerId')==owner and string(a,'status')==outcome_status(outcome) and string(a,'paymentProvider')=='demo' and (string(a,'paymentIntentId')=='demo-'+order if outcome=='success' else string(a,'failureReason')=='SIMULATED_DECLINE')
def payment_result(order,outcome): return {'code':200,'body':{'mode':'demo','status':outcome_status(outcome),'orderId':order}}
def check(d,e,now):
    order,owner,outcome=e['orderId'],e['ownerId'],e['outcome']
    if outcome not in ('success','declined'): return err(400,'Invalid demo outcome')
    a=get(d,'orders',{'orderId':s(order)})
    if not a or string(a,'ownerId')!=owner: return err(404,'Order not found')
    if replay(a,owner,order,outcome): return payment_result(order,outcome)
    if string(a,'status')!='RESERVED' or number(a,'expiresAt')<=now: return err(409,'Reservation not active')
    ids=a.get('seatIds',{}).get('SS',[])
    if not 1<=len(ids)<=10 or not string(a,'eventId') or number(a,'totalMinor')<=0: return err(409,'Invalid reservation')
    return None

def update(table,key,condition,expression,values):
    return {'Update':{'TableName':PREFIX+table,'Key':key,'ConditionExpression':condition,'UpdateExpression':expression,'ExpressionAttributeNames':{'#s':'status'},'ExpressionAttributeValues':values}}
def make_writes(a,order,owner,outcome,now):
    success=outcome=='success'; status=outcome_status(outcome)
    vals={':r':s('RESERVED'),':owner':s(owner),':now':n(now),':target':s(status),':demo':s('demo'),':total':a['totalMinor']}
    expr='SET #s = :target, paymentProvider = :demo'
    if success: expr+=', paymentIntentId = :pi'; vals[':pi']=s('demo-'+order)
    else: expr+=', failureReason = :reason'; vals[':reason']=s('SIMULATED_DECLINE')
    writes=[update('orders',{'orderId':s(order)},'#s = :r AND ownerId = :owner AND expiresAt > :now AND totalMinor = :total',expr,vals)]
    for seat in a['seatIds']['SS']:
        writes.append(update('seats',{'eventId':a['eventId'],'seatId':s(seat)},'#s = :r AND reservationId = :id AND expiresAt > :now','SET #s = :target REMOVE '+('expiresAt' if success else 'reservationId, expiresAt')+' ADD version :one',{':r':s('RESERVED'),':id':s(order),':now':n(now),':target':s('SOLD' if success else 'AVAILABLE'),':one':n(1)}))
        if success:
            # Deterministic UUID is safe for retries; the order transaction is the uniqueness guard.
            ticket=str(uuid.uuid5(uuid.NAMESPACE_URL,'eventhub:ticket:'+order+':'+seat))
            item={'ticketId':s(ticket),'orderId':s(order),'ownerId':s(owner),'eventId':a['eventId'],'seatId':s(seat),'createdAt':s(datetime.fromtimestamp(now,timezone.utc).isoformat().replace('+00:00','Z')),'status':s('VALID'),'paymentProvider':s('demo')}
            writes.append({'Put':{'TableName':PREFIX+'tickets','Item':item,'ConditionExpression':'attribute_not_exists(ticketId)'}})
    return writes

def commit(d,e,now):
    previous=check(d,e,now)
    if previous: return previous
    order,owner,outcome=e['orderId'],e['ownerId'],e['outcome']
    a=get(d,'orders',{'orderId':s(order)})
    # Recheck snapshot; DynamoDB conditions enforce the final result if another request races.
    if string(a,'ownerId')!=owner: return err(404,'Order not found')
    if replay(a,owner,order,outcome): return payment_result(order,outcome)
    if string(a,'status')!='RESERVED' or number(a,'expiresAt')<=now: return err(409,'Reservation not active')
    try: d.transact_write_items(TransactItems=make_writes(a,order,owner,outcome,now))
    except ClientError as ex:
        if ex.response['Error']['Code']!='TransactionCanceledException': raise
        latest=get(d,'orders',{'orderId':s(order)})
        if replay(latest,owner,order,outcome): return payment_result(order,outcome)
        return err(409,'Reservation changed; refresh order')
    return payment_result(order,outcome)

def payment_gateway(e):
    claims=e.get('requestContext',{}).get('authorizer',{}).get('jwt',{}).get('claims',{})
    if claims.get('token_use')!='access' or claims.get('client_id')!=os.environ['CLIENT_ID'] or not claims.get('sub'): return response(401,{'message':'Access token required'})
    order=e.get('pathParameters',{}).get('id',''); outcome=(e.get('queryStringParameters') or {}).get('outcome','success')
    try: uuid.UUID(order)
    except (ValueError,TypeError): return response(400,{'message':'Invalid order ID'})
    if outcome not in ('success','declined'): return response(400,{'message':'Invalid demo outcome'})
    payload={'orderId':order,'ownerId':claims['sub'],'outcome':outcome}
    from botocore.config import Config
    result=boto3.client('stepfunctions',config=Config(read_timeout=25,connect_timeout=3,retries={'total_max_attempts':1})).start_sync_execution(stateMachineArn=os.environ['WORKFLOW_ARN'],input=json.dumps(payload))
    if result.get('status')!='SUCCEEDED': return response(503,{'message':'Payment result uncertain. Check order history before retrying.'})
    value=json.loads(result['output']); return response(value['code'],value['body'])

def published(d,event): return string(get(d,'events',{'eventId':s(event)}),'status')=='PUBLISHED'
def valid_event(event): return isinstance(event,str) and 0<len(event)<=200 and all(c.isalnum() or c in '-_' for c in event)
def socket_route(e):
    d=db(); ctx=e['requestContext']; cid=ctx['connectionId']; route=ctx['routeKey']
    if route=='$disconnect': d.delete_item(TableName=PREFIX+'connections',Key={'connectionId':s(cid)}); return response(200,{})
    if route!='$connect': return response(400,{'message':'Read-only subscription'})
    event=(e.get('queryStringParameters') or {}).get('eventId','')
    if not valid_event(event) or not published(d,event): return response(404,{'message':'Event not found'})
    d.put_item(TableName=PREFIX+'connections',Item={'connectionId':s(cid),'eventId':s(event),'ttl':n(int(time.time())+7200)})
    return response(200,{})
def broadcast(e):
    d=db(); management=boto3.client('apigatewaymanagementapi',endpoint_url=os.environ['WS_MANAGEMENT_URL'])
    ids={r['dynamodb']['Keys']['eventId']['S'] for r in e['Records']}
    for event in ids:
        if not published(d,event): continue
        kwargs={'TableName':PREFIX+'connections','IndexName':'event','KeyConditionExpression':'eventId = :e','ExpressionAttributeValues':{':e':s(event)}}
        while True:
            result=d.query(**kwargs)
            for a in result.get('Items',[]):
                if number(a,'ttl')<=int(time.time()): continue
                cid=string(a,'connectionId')
                try: management.post_to_connection(ConnectionId=cid,Data=json.dumps({'type':'seat-change','eventId':event}).encode())
                except ClientError as ex:
                    if ex.response['Error']['Code']=='GoneException': d.delete_item(TableName=PREFIX+'connections',Key={'connectionId':s(cid)})
                    else: raise
            if not result.get('LastEvaluatedKey'): break
            kwargs['ExclusiveStartKey']=result['LastEvaluatedKey']
    return {'events':len(ids)}

# Tiny RESP client for GET and SET EX only; TLS and private security groups protect transport.
def redis_command(*parts):
    host=os.environ['REDIS_HOST']; data=[p.encode() if isinstance(p,str) else p for p in parts]
    wire=b'*'+str(len(data)).encode()+b'\r\n'+b''.join(b'$'+str(len(p)).encode()+b'\r\n'+p+b'\r\n' for p in data)
    with socket.create_connection((host,6379),timeout=1.0) as raw:
        with ssl.create_default_context().wrap_socket(raw,server_hostname=host) as tls:
            tls.settimeout(1.0); tls.sendall(wire)
            with tls.makefile('rb') as f:
                line=f.readline(128)
                if line.startswith(b'+'): return line[1:].strip()
                if line.startswith(b'$'):
                    size=int(line[1:]);
                    if size==-1: return None
                    if size<0 or size>1024*1024: raise ValueError('Cache response size')
                    value=f.read(size)
                    if len(value)!=size or f.read(2)!=b'\r\n': raise ValueError('Incomplete cache response')
                    return value
                raise ValueError('Redis response error')
def seat_view(a,now):
    item={k:(int(v['N']) if 'N' in v else v['S']) for k,v in a.items() if k in ('eventId','seatId','section','row','number','priceMinor','status','version') and ('N' in v or 'S' in v)}
    if item.get('status')=='RESERVED' and number(a,'expiresAt')<=now: item['status']='AVAILABLE'
    return item
def cache_seats(e):
    event=(e.get('pathParameters') or {}).get('id',''); d=db()
    if not valid_event(event) or not published(d,event): return response(404,{'message':'Event not found'})
    key='eventhub:seats:'+event; fresh=(e.get('queryStringParameters') or {}).get('fresh')=='1'
    if not fresh:
        try:
            hit=redis_command('GET',key)
            if hit is not None: return response(200,{**json.loads(hit),'cache':'HIT'})
        except (OSError,ValueError): pass
    r=d.query(TableName=PREFIX+'seats',KeyConditionExpression='eventId = :e',ExpressionAttributeValues={':e':s(event)},ConsistentRead=True,Limit=100)
    body={'items':[seat_view(a,int(time.time())) for a in r.get('Items',[])],'truncated':bool(r.get('LastEvaluatedKey'))}
    try: redis_command('SET',key,json.dumps(body),'EX','3')
    except (OSError,ValueError): return response(200,{**body,'cache':'BYPASS'})
    return response(200,{**body,'cache':'MISS'})

def handler(event,context):
    mode=os.environ['HANDLER_MODE']
    if mode=='gateway': return payment_gateway(event)
    if mode=='workflow':
        if event['action']=='check':
            result=check(db(),event,int(time.time())); return {'proceed':result is None,'result':result or {}}
        if event['action']=='commit': return commit(db(),event,int(time.time()))
        raise ValueError('Unknown workflow action')
    if mode=='socket': return socket_route(event)
    if mode=='broadcast': return broadcast(event)
    if mode=='cache': return cache_seats(event)
    raise ValueError('Unknown handler mode')

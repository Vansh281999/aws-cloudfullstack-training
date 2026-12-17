import os, sys, unittest, importlib.util, types
from pathlib import Path
from unittest.mock import MagicMock, patch
# Local pure logic tests don't require an AWS session or installed SDK. CI installs boto3.
try: import boto3
except ImportError:
    sys.modules['boto3']=types.ModuleType('boto3');sys.modules['boto3'].client=MagicMock()
    botocore=types.ModuleType('botocore');errors=types.ModuleType('botocore.exceptions')
    class ClientError(Exception):
        def __init__(self,response,operation): self.response=response;super().__init__(operation)
    errors.ClientError=ClientError;sys.modules['botocore']=botocore;sys.modules['botocore.exceptions']=errors
spec=importlib.util.spec_from_file_location('worker',Path(__file__).resolve().parents[2]/'infrastructure/advanced-worker/handler.py');w=importlib.util.module_from_spec(spec);spec.loader.exec_module(w)
NOW=1000; E={'orderId':'order','ownerId':'customer','outcome':'success'}
def order(status='RESERVED',expiry=1600,owner='customer'):
    return {'orderId':w.s('order'),'ownerId':w.s(owner),'eventId':w.s('event'),'seatIds':{'SS':['A1','A2']},'status':w.s(status),'expiresAt':w.n(expiry),'totalMinor':w.n(5000)}
def mockdb(a):
    d=MagicMock();d.get_item.return_value={'Item':a};return d
class PaymentTests(unittest.TestCase):
    def test_success(self):
        d=mockdb(order());self.assertEqual(w.commit(d,E,NOW)['body']['status'],'PAID'); writes=d.transact_write_items.call_args.kwargs['TransactItems'];self.assertEqual(len(writes),5);self.assertEqual(sum('Put' in v for v in writes),2);self.assertIn('ownerId',writes[0]['Update']['ConditionExpression']);self.assertIn('reservationId',writes[1]['Update']['ConditionExpression'])
    def test_decline(self):
        d=mockdb(order());self.assertEqual(w.commit(d,{**E,'outcome':'declined'},NOW)['body']['status'],'PAYMENT_FAILED');writes=d.transact_write_items.call_args.kwargs['TransactItems'];self.assertEqual(len(writes),3);self.assertTrue(all('Update' in v for v in writes));self.assertEqual(writes[1]['Update']['ExpressionAttributeValues'][':target'],w.s('AVAILABLE'))
    def test_wrong_owner(self):
        d=mockdb(order(owner='other'));self.assertEqual(w.commit(d,E,NOW)['code'],404);d.transact_write_items.assert_not_called()
    def test_missing(self): self.assertEqual(w.commit(mockdb({}),E,NOW)['code'],404)
    def test_expired(self):
        d=mockdb(order(expiry=NOW));self.assertEqual(w.commit(d,E,NOW)['code'],409);d.transact_write_items.assert_not_called()
    def test_cancelled(self): self.assertEqual(w.commit(mockdb(order('CANCELLED')),E,NOW)['code'],409)
    def test_invalid_outcome(self): self.assertEqual(w.commit(mockdb(order()),{**E,'outcome':'wrong'},NOW)['code'],400)
    def test_replay_success(self):
        a=order('PAID');a.update(paymentProvider=w.s('demo'),paymentIntentId=w.s('demo-order'));d=mockdb(a);self.assertEqual(w.commit(d,E,NOW)['code'],200);d.transact_write_items.assert_not_called()
    def test_replay_decline(self):
        a=order('PAYMENT_FAILED');a.update(paymentProvider=w.s('demo'),failureReason=w.s('SIMULATED_DECLINE'));d=mockdb(a);self.assertEqual(w.commit(d,{**E,'outcome':'declined'},NOW)['code'],200);d.transact_write_items.assert_not_called()
    def test_cannot_decline_paid(self): self.assertEqual(w.commit(mockdb(order('PAID')),{**E,'outcome':'declined'},NOW)['code'],409)
    def test_conflict(self):
        d=mockdb(order());d.transact_write_items.side_effect=w.ClientError({'Error':{'Code':'TransactionCanceledException'}},'TransactWriteItems');self.assertEqual(w.commit(d,E,NOW)['code'],409)
    def test_deterministic_ticket(self):
        a=w.make_writes(order(),'order','customer','success',NOW);b=w.make_writes(order(),'order','customer','success',NOW+1);self.assertEqual(a[2]['Put']['Item']['ticketId'],b[2]['Put']['Item']['ticketId'])
class SeatTests(unittest.TestCase):
    def test_expired_available(self):
        a={'seatId':w.s('A1'),'status':w.s('RESERVED'),'expiresAt':w.n(NOW),'reservationId':w.s('private')};self.assertEqual(w.seat_view(a,NOW),{'seatId':'A1','status':'AVAILABLE'})
    def test_unexpired_reserved(self): self.assertEqual(w.seat_view({'status':w.s('RESERVED'),'expiresAt':w.n(NOW+1)},NOW)['status'],'RESERVED')
    def test_public_id(self): self.assertTrue(w.valid_event('demo-1'));self.assertFalse(w.valid_event('../private'))
    def test_cache_miss_then_hit(self):
        d=mockdb({'status':w.s('PUBLISHED')});d.query.return_value={'Items':[{'seatId':w.s('A1'),'status':w.s('AVAILABLE')}]};e={'pathParameters':{'id':'demo-1'}}
        with patch.object(w,'db',return_value=d),patch.object(w,'redis_command',return_value=None): self.assertIn('MISS',w.cache_seats(e)['body'])
        with patch.object(w,'db',return_value=d),patch.object(w,'redis_command',return_value=b'{"items":[],"truncated":false}'): self.assertIn('HIT',w.cache_seats(e)['body'])
        self.assertEqual(d.query.call_count,1)
    def test_gateway_requires_access_token(self): self.assertEqual(w.payment_gateway({})['statusCode'],401)
if __name__=='__main__':unittest.main()

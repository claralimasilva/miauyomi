"""Fast HTTP boundary checks; no PG or AWS or network."""
from io import BytesIO
from uuid import uuid4
import json
import unittest
from gateway import application, PREFIX
from protocol import MAX_COMPRESSED

TOKEN=str(uuid4())
GEN=str(uuid4())

class Gate:
    def head(self, token):
        if token != TOKEN:
            raise PermissionError()
        return GEN, 0
    def reserve(self, token, head, size, digest):
        assert token == TOKEN and head == (GEN,0)
        return str(uuid4())

class NoRead:
    def read(self, _):
        raise AssertionError("oversize, unauthenticated or invalid request read body")

class BoundaryTest(unittest.TestCase):
    def send(self, method, route, data=b"", auth="Bearer "+TOKEN, length=None, mime="application/json", unread=False):
        env={"REQUEST_METHOD":method,"PATH_INFO":PREFIX+route,"QUERY_STRING":"",
             "HTTP_AUTHORIZATION":auth,"CONTENT_TYPE":mime,"CONTENT_LENGTH":str(len(data) if length is None else length),
             "wsgi.input": NoRead() if unread else BytesIO(data)}
        out=[]
        payload=b"".join(application(Gate())(env,lambda code, headers:out.append((code,dict(headers)))))
        self.assertEqual(out[0][1]["Cache-Control"],"no-store")
        return int(out[0][0].split()[0]),json.loads(payload)
    def test_unauthorized_does_not_read(self):
        self.assertEqual(403,self.send("POST","/reserve",auth="",unread=True)[0])
        self.assertEqual(403,self.send("POST","/reserve",auth="Bearer invalid",unread=True)[0])
        self.assertEqual(403,self.send("POST","/reserve",auth="Bearer "+str(uuid4()),unread=True)[0])
    def test_size_limit_before_read(self):
        self.assertEqual(413,self.send("POST","/reserve",length=2049,unread=True)[0])
        self.assertEqual(413,self.send("PUT","/"+str(uuid4())+"/upload",mime="application/gzip",
                                      length=MAX_COMPRESSED+1,unread=True)[0])
    def test_valid_control_and_untrusted_fields(self):
        request={"generation":GEN,"revision":0,"bytes":10,"sha256":"0"*64}
        self.assertEqual(201,self.send("POST","/reserve",json.dumps(request).encode())[0])
        for extra in ({"owner":"someone"},{"client":"app"},{"revision":True},{"bytes":True},{"sha256":123}):
            self.assertEqual(400,self.send("POST","/reserve",json.dumps({**request,**extra}).encode())[0])
        self.assertEqual(400,self.send("POST","/reserve",b'{"bytes":1,"bytes":2}')[0])
    def test_no_external_or_cleanup_routes(self):
        self.assertEqual(404,self.send("POST","/cleanup",unread=True)[0])
        self.assertEqual(404,self.send("GET","/https://other",unread=True)[0])

if __name__ == "__main__":
    unittest.main()

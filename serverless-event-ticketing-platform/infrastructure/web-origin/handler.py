import base64
import mimetypes
import os
import re
import boto3
from botocore.exceptions import ClientError

s3 = boto3.client("s3")
ASSET = re.compile(r"/assets/[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*\Z")
MAX_SIZE = 3 * 1024 * 1024

def response(code, body):
    return {"statusCode": code, "headers": {"content-type": "text/plain; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff"}, "body": body}

def handler(event, context):
    path = event.get("rawPath", "")
    if event.get("requestContext", {}).get("http", {}).get("method") != "GET":
        return response(405, "Method not allowed")
    if path == "/":
        key = "index.html"
    elif ASSET.fullmatch(path) and not any(x in (".", "..") for x in path.split("/")):
        key = path[1:]
    else:
        return response(404, "Not found")
    try:
        obj = s3.get_object(Bucket=os.environ["WEBSITE_BUCKET"], Key=key)
        stream = obj["Body"]
        try:
            if obj["ContentLength"] > MAX_SIZE:
                return response(413, "Asset too large")
            data = stream.read(MAX_SIZE + 1)
        finally:
            stream.close()
        if len(data) > MAX_SIZE:
            return response(413, "Asset too large")
    except ClientError as exc:
        if exc.response.get("Error", {}).get("Code") in ("NoSuchKey", "404", "AccessDenied", "403"):
            return response(404, "Not found")
        raise
    content_type = {".js": "application/javascript", ".css": "text/css", ".html": "text/html; charset=utf-8"}.get(os.path.splitext(key)[1], mimetypes.guess_type(key)[0] or "application/octet-stream")
    return {"statusCode": 200, "isBase64Encoded": True,
            "headers": {"content-type": content_type,
                        "cache-control": "no-cache, max-age=0, must-revalidate" if key == "index.html" else "public, max-age=31536000, immutable",
                        "x-content-type-options": "nosniff", "referrer-policy": "strict-origin-when-cross-origin"},
            "body": base64.b64encode(data).decode("ascii")}

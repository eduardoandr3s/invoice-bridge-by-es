FROM python:3.13-alpine
COPY provider.py /provider.py
RUN mkdir /data && chown 10001 /data
USER 10001
VOLUME /data
ENTRYPOINT ["python","-I","/provider.py"]

import os,socket,sys,threading
s=socket.create_connection(("127.0.0.1",int(sys.argv[1])))
def up():
    try:
        while True:
            d=os.read(0,65536)
            if not d:
                break
            s.sendall(d)
    except OSError:
        pass
    os._exit(0)
threading.Thread(target=up,daemon=True).start()
out=sys.stdout.buffer
try:
    while True:
        d=s.recv(65536)
        if not d:
            break
        out.write(d)
        out.flush()
except OSError:
    pass

import os, sys, time
while not all(os.path.exists(p) for p in sys.argv[1:]): time.sleep(5)

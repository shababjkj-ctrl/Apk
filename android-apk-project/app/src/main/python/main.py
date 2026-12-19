import asyncio
import os
import sys


def run_app():
    data_dir = os.environ.get("FTC_DATA_DIR") or os.path.dirname(os.path.abspath(__file__))
    os.environ.setdefault("FTC_DATA_DIR", data_dir)
    os.environ.setdefault("PORT", "20000")

    base_dir = os.path.dirname(os.path.abspath(__file__))
    if base_dir not in sys.path:
        sys.path.insert(0, base_dir)

    import app as ftc_app
    asyncio.run(ftc_app.main())


if __name__ == "__main__":
    run_app()

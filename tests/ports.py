import os

OFFSET = int(os.environ.get('PROXYCTL_TEST_PORT_OFFSET', '0'))
if not 0 <= OFFSET <= 30000:
    raise ValueError('PROXYCTL_TEST_PORT_OFFSET must be between 0 and 30000')


def test_port(number):
    return number + OFFSET

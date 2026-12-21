import { Button } from '@/components/ui/button';
import { EmptyState } from '@/components/ui/empty-state';
import { ROUTES } from '@/router/routes';

import { jumpUrl } from '@/utils/utils';

const NotFound: CuteType.FC = () => {
  return (
    <div className="flex min-h-screen items-center justify-center bg-background px-6">
      <EmptyState
        title={<span className="text-4xl font-semibold">404</span>}
        description="抱歉，你访问的页面不存在。"
        action={
          <Button onClick={() => jumpUrl(ROUTES.HOME)}>返回首页</Button>
        }
      />
    </div>
  );
};

export default NotFound;

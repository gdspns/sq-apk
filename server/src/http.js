// 包装 async Express handler/middleware，把 Promise rejection 交给错误处理中间件。
export const asyncHandler = (fn) => (req, res, next) =>
  Promise.resolve(fn(req, res, next)).catch(next);
